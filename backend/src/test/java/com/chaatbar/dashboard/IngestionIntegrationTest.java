package com.chaatbar.dashboard;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import java.io.ByteArrayOutputStream;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** One Spring context (the workbook is parsed once); tests run in order and build on each other. */
@SpringBootTest
@AutoConfigureMockMvc
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class IngestionIntegrationTest {
    @TempDir static Path tmp;
    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("app.data-dir", () -> tmp.toString()); r.add("app.admin-key", () -> "admin-secret"); r.add("app.pos-api-key", () -> "pos-secret");
        r.add("app.sync-initial-delay-ms", () -> "3600000");
    }

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper mapper;

    private JsonNode dataset() throws Exception { return mapper.readTree(mvc.perform(get("/api/dataset")).andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray()); }
    private static int paid(JsonNode ds) { int n = 0; for (JsonNode d : ds.get("daily")) n += d.get("n").asInt(); return n; }

    private static byte[] pdf(String... lines) throws Exception {
        try (PDDocument doc = new PDDocument(); var out = new ByteArrayOutputStream()) {
            PDPage page = new PDPage(); doc.addPage(page);
            try (var cs = new PDPageContentStream(doc, page)) {
                cs.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 11); cs.beginText(); cs.setLeading(15); cs.newLineAtOffset(50, 720);
                for (String l : lines) { cs.showText(l); cs.newLine(); }
                cs.endText();
            }
            doc.save(out); return out.toByteArray();
        }
    }

    private static final String ORDER = """
        {"externalId":"T-1001","timestamp":"2026-12-01T19:10:00","channel":"dine-in","status":"Paid","subtotal":20.00,"tax":1.95,"total":21.95,"tip":3.00,
         "payments":[{"method":"card","amount":24.95}],"lines":[{"name":"Pani Puri","category":"Chaat","qty":2,"unitPrice":7.99},{"name":"Brand New Special","category":"Chaat","qty":1,"unitPrice":4.02}]}""";

    @Test @Order(1)
    void webhookRequiresKeyAndAcceptsOrdersIdempotently() throws Exception {
        int before = paid(dataset());
        mvc.perform(post("/api/pos/orders").contentType("application/json").content(ORDER)).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/pos/orders").header("X-Api-Key", "wrong").contentType("application/json").content(ORDER)).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/pos/orders").header("X-Api-Key", "pos-secret").contentType("application/json").content(ORDER)).andExpect(status().isOk());
        assertEquals(before + 1, paid(dataset()));
        mvc.perform(post("/api/pos/orders").header("X-Api-Key", "pos-secret").contentType("application/json").content(ORDER)).andExpect(status().isOk());
        JsonNode ds = dataset();
        assertEquals(before + 1, paid(ds), "re-sending the same externalId must not double count");
        assertEquals(21.95, ds.get("daily").get("2026-12-01").get("gross").asDouble(), 0.001);
        assertEquals(24.95, ds.get("daily").get("2026-12-01").get("card").asDouble(), 0.001);
        boolean found = false; for (JsonNode it : ds.get("items")) if (it.get(0).asText().equals("Brand New Special")) found = true;
        assertTrue(found, "items that only exist in live orders are added to the menu analysis");
        assertEquals(1, ds.get("sources").get("posOrders").asInt());
    }

    @Test @Order(2)
    void webhookRejectsBadOrders() throws Exception {
        mvc.perform(post("/api/pos/orders").header("X-Api-Key", "pos-secret").contentType("application/json").content("{\"externalId\":\"x\",\"timestamp\":\"yesterday\"}")).andExpect(status().isUnprocessableEntity());
        mvc.perform(post("/api/pos/orders").header("X-Api-Key", "pos-secret").contentType("application/json").content("not json")).andExpect(status().isBadRequest());
    }

    @Test @Order(3)
    void invoicePdfIsParsedIntoADocument() throws Exception {
        byte[] bytes = pdf("Sharma Wholesale Foods", "Invoice No: INV-20458", "Date: 2026-11-25", "Paneer 10 kg 2 x 12.50 25.00", "Potatoes 50 lb 1 x 40.00 40.00",
                "Subtotal $65.00", "Sales Tax $5.36", "Total Due $70.36");
        var res = mvc.perform(multipart("/api/uploads").file(new MockMultipartFile("file", "inv.pdf", "application/pdf", bytes)).header("X-Admin-Key", "admin-secret")).andExpect(status().isOk()).andReturn();
        JsonNode doc = mapper.readTree(res.getResponse().getContentAsString()).get("document");
        assertEquals("Sharma Wholesale Foods", doc.get("vendor").asText());
        assertEquals("INV-20458", doc.get("number").asText());
        assertEquals("2026-11-25", doc.get("date").asText());
        assertEquals(70.36, doc.get("total").asDouble(), 0.001);
        assertEquals(5.36, doc.get("tax").asDouble(), 0.001);
        assertEquals(65.00, doc.get("subtotal").asDouble(), 0.001);
        assertEquals("high", doc.get("confidence").asText());
        assertTrue(doc.get("lines").size() >= 2);
        JsonNode ds = dataset();
        assertEquals(1, ds.get("docs").size());
        // documents are an expense ledger: sales are unchanged
        assertEquals(21.95, ds.get("daily").get("2026-12-01").get("gross").asDouble(), 0.001);
    }

    @Test @Order(4)
    void badUploadsAreRejectedAndLogged() throws Exception {
        var admin = "admin-secret";
        mvc.perform(multipart("/api/uploads").file(new MockMultipartFile("file", "a.pdf", "application/pdf", pdf("hello world", "no money here")))
                .header("X-Admin-Key", admin)).andExpect(status().isUnprocessableEntity());
        mvc.perform(multipart("/api/uploads").file(new MockMultipartFile("file", "scan.pdf", "application/pdf", pdf()))
                .header("X-Admin-Key", admin)).andExpect(status().isUnprocessableEntity());
        mvc.perform(multipart("/api/uploads").file(new MockMultipartFile("file", "fake.pdf", "application/pdf", "not a pdf".getBytes())).header("X-Admin-Key", admin)).andExpect(status().isUnprocessableEntity());
        mvc.perform(multipart("/api/uploads").file(new MockMultipartFile("file", "x.exe", "application/octet-stream", new byte[]{1, 2})).header("X-Admin-Key", admin)).andExpect(status().isUnprocessableEntity());
        int before = paid(dataset());
        mvc.perform(multipart("/api/uploads").file(new MockMultipartFile("file", "broken.xlsx", "application/octet-stream", "garbage".getBytes())).header("X-Admin-Key", admin)).andExpect(status().is4xxClientError());
        assertEquals(before, paid(dataset()), "an invalid workbook must leave the existing data untouched");
        mvc.perform(multipart("/api/uploads").file(new MockMultipartFile("file", "a.pdf", "application/pdf", pdf("x")))).andExpect(status().isUnauthorized());
        JsonNode imports = dataset().get("imports");
        assertTrue(imports.size() >= 5);
        assertEquals("rejected", imports.get(0).get("status").asText());
    }

    @Test @Order(5)
    void documentCanBeDeleted() throws Exception {
        String id = dataset().get("docs").get(0).get("id").asText();
        mvc.perform(delete("/api/documents/" + id).header("X-Admin-Key", "admin-secret")).andExpect(status().isOk());
        assertEquals(0, dataset().get("docs").size());
        mvc.perform(delete("/api/documents/" + id).header("X-Admin-Key", "admin-secret")).andExpect(status().isNotFound());
    }
}
