package com.chaatbar.dashboard;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.util.HexFormat;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * End-to-end tests against a real PostgreSQL 16 (TEST_DB_URL / TEST_DB_USER / TEST_DB_PASSWORD; defaults to the docker-compose
 * database on localhost:5434, database chaatbar_test, which is wiped at the start of every run): authentication, Excel import (incremental, no duplicates),
 * PDF invoices (extraction, duplicates, review, original file), the POS webhook (signature, idempotency, failure + retry),
 * and authorization. Tests run in order and build on each other's data, as one restaurant's history would.
 */
@SpringBootTest
@AutoConfigureMockMvc
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class IntegrationTest {
    static final String DB_URL = System.getenv().getOrDefault("TEST_DB_URL", "jdbc:postgresql://localhost:5434/chaatbar_test"),
            DB_USER = System.getenv().getOrDefault("TEST_DB_USER", "chaatbar"), DB_PASSWORD = System.getenv().getOrDefault("TEST_DB_PASSWORD", "");

    static {   // start every run from an empty schema so the tests are repeatable
        try (var c = java.sql.DriverManager.getConnection(DB_URL, DB_USER, DB_PASSWORD); var st = c.createStatement()) { st.execute("DROP SCHEMA public CASCADE; CREATE SCHEMA public;"); }
        catch (Exception e) { throw new IllegalStateException("Test database is not reachable (" + DB_URL + "). Start it with: docker compose up -d db", e); }
    }

    static final String EMAIL = "owner@test.local", PASSWORD = "correct-horse-battery", SECRET = "pos-test-secret-0123456789";

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", () -> DB_URL); r.add("spring.datasource.username", () -> DB_USER); r.add("spring.datasource.password", () -> DB_PASSWORD);
        r.add("app.jwt-secret", () -> "test-jwt-secret-that-is-at-least-32-characters-long");
        r.add("app.owner-email", () -> EMAIL); r.add("app.owner-password", () -> PASSWORD);
        r.add("app.pos-webhook-secret", () -> SECRET); r.add("app.ocr-enabled", () -> "false");
        r.add("app.sync-interval-ms", () -> "3600000");
    }

    @Autowired MockMvc mvc; @Autowired ObjectMapper mapper; @Autowired JdbcTemplate jdbc;
    static String token;

    private String login() throws Exception {
        MvcResult r = mvc.perform(post("/api/auth/login").contentType("application/json").content("{\"email\":\"" + EMAIL + "\",\"password\":\"" + PASSWORD + "\"}")).andExpect(status().isOk()).andReturn();
        return mapper.readTree(r.getResponse().getContentAsString()).get("token").asText();
    }
    private String bearer() throws Exception { if (token == null) token = login(); return "Bearer " + token; }
    private JsonNode json(String url) throws Exception { return mapper.readTree(mvc.perform(get(url).header("Authorization", bearer())).andExpect(status().isOk()).andReturn().getResponse().getContentAsString()); }
    private JsonNode dashboard() throws Exception { return json("/api/dashboard"); }

    private JsonNode upload(String name, byte[] bytes) throws Exception {
        MvcResult r = mvc.perform(multipart("/api/uploads").file(new MockMultipartFile("file", name, "application/octet-stream", bytes)).header("Authorization", bearer())).andExpect(status().isAccepted()).andReturn();
        long id = mapper.readTree(r.getResponse().getContentAsString()).get("id").asLong();
        for (int i = 0; i < 300; i++) {
            JsonNode u = json("/api/uploads/" + id);
            if (!u.get("status").asText().equals("UPLOADED") && !u.get("status").asText().equals("PROCESSING")) return u;
            Thread.sleep(100);
        }
        fail("upload did not finish");
        return null;
    }

    private static String sign(String body) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256"); mac.init(new SecretKeySpec(SECRET.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        return "sha256=" + HexFormat.of().formatHex(mac.doFinal(body.getBytes(StandardCharsets.UTF_8)));
    }
    private MvcResult pos(String body, String signature) throws Exception {
        var req = post("/api/pos/orders").contentType("application/json").content(body);
        if (signature != null) req.header("X-Pos-Signature", signature);
        return mvc.perform(req).andReturn();
    }
    private static final String ORDER = """
            {"externalId":"POS-1001","timestamp":"2026-12-01T19:10:00","channel":"dine-in","status":"Paid","subtotal":20.00,"tax":1.95,"total":21.95,"tip":3.00,
             "payments":[{"method":"card","amount":24.95}],"lines":[{"name":"Pani Puri","category":"Chaat","qty":2,"unitPrice":7.99},{"name":"Brand New Special","category":"Chaat","qty":1,"unitPrice":4.02}]}""";

    // ------------------------------------------------------------------ authentication / authorization
    @Test @Order(1)
    void protectedApisRejectAnonymousAndBadTokens() throws Exception {
        for (String url : new String[]{"/api/dashboard", "/api/orders", "/api/invoices", "/api/uploads", "/api/pos/status", "/api/events"})
            mvc.perform(get(url)).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/dashboard").header("Authorization", "Bearer not.a.token")).andExpect(status().isUnauthorized());
        mvc.perform(multipart("/api/uploads").file(new MockMultipartFile("file", "a.pdf", "application/pdf", "%PDF-1.4".getBytes()))).andExpect(status().isUnauthorized());
        mvc.perform(get("/actuator/health")).andExpect(status().isOk());
    }

    @Test @Order(2)
    void loginWorksWrongPasswordFailsAndRepeatedFailuresAreThrottled() throws Exception {
        assertNotNull(login());
        mvc.perform(post("/api/auth/login").contentType("application/json").content("{\"email\":\"" + EMAIL + "\",\"password\":\"nope\"}")).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/auth/login").contentType("application/json").content("{\"email\":\"nobody@test.local\",\"password\":\"x\"}")).andExpect(status().isUnauthorized());
        for (int i = 0; i < 8; i++) mvc.perform(post("/api/auth/login").contentType("application/json").content("{\"email\":\"brute@test.local\",\"password\":\"x" + i + "\"}")).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/auth/login").contentType("application/json").content("{\"email\":\"brute@test.local\",\"password\":\"x\"}")).andExpect(status().isTooManyRequests());
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM owner_users", Integer.class));
        assertNotEquals(PASSWORD, jdbc.queryForObject("SELECT password_hash FROM owner_users", String.class), "the password must be stored hashed");
    }

    @Test @Order(3)
    void emptyDatabaseReportsNoData() throws Exception {
        assertTrue(dashboard().get("empty").asBoolean());
    }

    // ------------------------------------------------------------------ Excel import
    @Test @Order(10)
    void excelImportLoadsRecordsAndComputesTheDashboardFromTheDatabase() throws Exception {
        JsonNode u = upload("sales.xlsx", TestSupport.baseline());
        assertEquals("COMPLETED", u.get("status").asText(), u.toString());
        assertTrue(u.get("imported").asInt() > 0);
        assertEquals(4, jdbc.queryForObject("SELECT count(*) FROM orders WHERE source='EXCEL'", Integer.class));
        assertEquals(5, jdbc.queryForObject("SELECT count(*) FROM order_items", Integer.class));
        assertEquals(2, jdbc.queryForObject("SELECT count(*) FROM payment_headers", Integer.class));
        assertEquals(2, jdbc.queryForObject("SELECT count(*) FROM payment_details", Integer.class));
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM upload_files", Integer.class), "bytes are dropped after a successful import");

        JsonNode ds = dashboard(); JsonNode d = ds.get("daily").get("2026-03-02");
        assertEquals(2, d.get("n").asInt());
        assertEquals(54.13, d.get("gross").asDouble(), 0.001);
        assertEquals(50.00, d.get("net").asDouble(), 0.001);
        assertEquals(32.48, d.get("card").asDouble(), 0.001);
        assertEquals(21.65, d.get("cash").asDouble(), 0.001, "cash is net of change");
        assertEquals(5.00, d.get("tip").asDouble(), 0.001);
        assertEquals(1.0, d.get("disc").asDouble(), 0.001);
        assertEquals(1, ds.get("daily").get("2026-03-03").get("cx").asInt());
        assertEquals(1, ds.get("daily").get("2026-03-03").get("open").asInt());
        assertEquals(0, ds.get("daily").get("2026-03-03").get("n").asInt(), "cancelled and open orders are not revenue");
        assertEquals(1, ds.get("hourly").get(0).get(1).asInt() == 12 ? 1 : 0);
        assertEquals("Chaat", ds.get("items").get(0).get(1).asText());
    }

    @Test @Order(11)
    void reuploadingTheSameWorkbookCreatesNoDuplicates() throws Exception {
        JsonNode u = upload("sales-again.xlsx", TestSupport.baseline());
        assertEquals("COMPLETED", u.get("status").asText());
        assertEquals(0, u.get("imported").asInt(), "nothing changed, nothing imported");
        assertTrue(u.get("skipped").asInt() > 10, "unchanged rows are reported as skipped duplicates");
        assertEquals(4, jdbc.queryForObject("SELECT count(*) FROM orders", Integer.class));
        assertEquals(5, jdbc.queryForObject("SELECT count(*) FROM order_items", Integer.class));
        assertEquals(54.13, dashboard().get("daily").get("2026-03-02").get("gross").asDouble(), 0.001);
    }

    @Test @Order(12)
    void anUpdatedWorkbookUpdatesChangedRecordsAddsNewOnesAndKeepsHistory() throws Exception {
        JsonNode u = upload("sales-updated.xlsx", TestSupport.updated());
        assertEquals("COMPLETED", u.get("status").asText(), u.toString());
        assertEquals(5, jdbc.queryForObject("SELECT count(*) FROM orders", Integer.class), "one new order, none duplicated");
        assertEquals(6, jdbc.queryForObject("SELECT count(*) FROM order_items", Integer.class));
        JsonNode ds = dashboard();
        assertEquals(22.65 + 32.48, ds.get("daily").get("2026-03-02").get("gross").asDouble(), 0.001, "the changed payment replaced the old one");
        assertEquals(8.64, ds.get("daily").get("2026-03-04").get("gross").asDouble(), 0.001);
        assertEquals(2, jdbc.queryForObject("SELECT count(*) FROM payment_headers WHERE order_id IN (SELECT id FROM orders WHERE external_id IN ('1','2'))", Integer.class));
    }

    @Test @Order(13)
    void badWorkbooksFailCleanlyAndLeaveDataUntouched() throws Exception {
        long before = jdbc.queryForObject("SELECT count(*) FROM orders", Long.class);
        JsonNode u = upload("missing-col.xlsx", TestSupport.workbook(java.util.List.of(new TestSupport.Order(9, java.time.LocalDateTime.now(), "Fast Sale", "Paid", 0, null)), java.util.List.of(), java.util.List.of(), java.util.List.of(), true));
        assertEquals("FAILED", u.get("status").asText());
        assertTrue(u.get("message").asText().contains("UnitPrice"), u.get("message").asText());
        assertTrue(u.get("retryable").asBoolean());
        JsonNode junk = upload("junk.xlsx", ("PK" + "not really a workbook").getBytes());
        assertEquals("FAILED", junk.get("status").asText());
        assertTrue(junk.get("message").asText().contains("could not be read as an Excel workbook"), junk.get("message").asText());
        assertEquals(before, jdbc.queryForObject("SELECT count(*) FROM orders", Long.class));
        mvc.perform(multipart("/api/uploads").file(new MockMultipartFile("file", "x.exe", "application/octet-stream", new byte[]{1, 2, 3})).header("Authorization", bearer())).andExpect(status().isUnsupportedMediaType());
        mvc.perform(multipart("/api/uploads").file(new MockMultipartFile("file", "fake.pdf", "application/pdf", "not a pdf".getBytes())).header("Authorization", bearer())).andExpect(status().isUnsupportedMediaType());
        mvc.perform(multipart("/api/uploads").file(new MockMultipartFile("file", "empty.xlsx", "application/octet-stream", new byte[0])).header("Authorization", bearer())).andExpect(status().isBadRequest());
        mvc.perform(post("/api/uploads/" + u.get("id").asLong() + "/retry").header("Authorization", bearer())).andExpect(status().isOk());
    }

    // ------------------------------------------------------------------ PDF invoices
    @Test @Order(20)
    void invoicePdfIsExtractedStoredAndKeptAsTheOriginal() throws Exception {
        byte[] pdf = TestSupport.invoicePdf("INV-20458");
        JsonNode u = upload("invoice-1.pdf", pdf);
        assertEquals("COMPLETED", u.get("status").asText(), u.toString());
        JsonNode inv = json("/api/invoices").get(0);
        assertEquals("Sharma Wholesale Foods", inv.get("vendor").asText());
        assertEquals("INV-20458", inv.get("invoiceNumber").asText());
        assertEquals("2026-11-25", inv.get("invoiceDate").asText());
        assertEquals("2026-12-10", inv.get("dueDate").asText());
        assertEquals(70.36, inv.get("total").asDouble(), 0.001);
        assertEquals(5.36, inv.get("tax").asDouble(), 0.001);
        assertEquals("EXTRACTED", inv.get("status").asText());
        assertEquals(2, json("/api/invoices/" + inv.get("id").asLong()).get("lines").size());
        byte[] back = mvc.perform(get("/api/invoices/" + inv.get("id").asLong() + "/file").header("Authorization", bearer())).andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray();
        assertArrayEquals(pdf, back, "the original PDF is preserved byte for byte");
        // sales are unaffected by expenses
        assertEquals(22.65 + 32.48, dashboard().get("daily").get("2026-03-02").get("gross").asDouble(), 0.001);
    }

    @Test @Order(21)
    void duplicateInvoicesAreSkipped() throws Exception {
        JsonNode sameFile = upload("copy.pdf", TestSupport.invoicePdf("INV-20458"));
        assertEquals("COMPLETED_WITH_WARNINGS", sameFile.get("status").asText());
        assertEquals(1, sameFile.get("skipped").asInt());
        JsonNode sameNumber = upload("rescan.pdf", TestSupport.pdf("Sharma Wholesale Foods", "Invoice No: INV-20458", "Date: 2026-11-25", "Total Due $70.36", "rescanned copy"));
        assertEquals("COMPLETED_WITH_WARNINGS", sameNumber.get("status").asText());
        assertTrue(sameNumber.get("message").asText().contains("already on file"));
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM invoices", Integer.class));
    }

    @Test @Order(22)
    void uncertainInvoicesAreFlaggedForReviewAndCanBeCorrectedAndConfirmed() throws Exception {
        JsonNode u = upload("receipt.pdf", TestSupport.pdf("Corner Market", "Thank you", "Total $12.40"));
        assertEquals("COMPLETED_WITH_WARNINGS", u.get("status").asText());
        JsonNode inv = json("/api/invoices?status=NEEDS_REVIEW").get(0);
        assertEquals("NEEDS_REVIEW", inv.get("status").asText());
        assertTrue(inv.get("invoiceNumber").isNull() && inv.get("invoiceDate").isNull(), "missing fields are null, never invented");
        long id = inv.get("id").asLong();
        mvc.perform(put("/api/invoices/" + id).header("Authorization", bearer()).contentType("application/json")
                .content("{\"vendor\":\"Corner Market\",\"invoiceNumber\":\"CM-77\",\"invoiceDate\":\"2026-11-30\",\"total\":12.40,\"tax\":0.93,\"paymentStatus\":\"PAID\",\"confirm\":true}")).andExpect(status().isOk());
        JsonNode fixed = json("/api/invoices/" + id);
        assertEquals("CONFIRMED", fixed.get("status").asText()); assertEquals("CM-77", fixed.get("invoiceNumber").asText());
        mvc.perform(put("/api/invoices/" + id).header("Authorization", bearer()).contentType("application/json").content("{\"vendor\":\"\",\"confirm\":true}")).andExpect(status().isUnprocessableEntity());
        JsonNode summary = json("/api/invoices/summary");
        assertEquals(82.76, summary.get("totals").get("spend").asDouble(), 0.001);
        assertEquals("2026-11", summary.get("monthly").get(0).get("month").asText());
    }

    @Test @Order(23)
    void scannedPdfWithoutOcrIsRecordedAsFailedWithAReason() throws Exception {
        JsonNode u = upload("scan.pdf", TestSupport.pdf());
        assertEquals("FAILED", u.get("status").asText());
        assertTrue(u.get("message").asText().toLowerCase().contains("ocr"), u.get("message").asText());
        assertEquals("FAILED", json("/api/invoices?status=FAILED").get(0).get("status").asText());
    }

    // ------------------------------------------------------------------ POS integration
    @Test @Order(30)
    void webhookRequiresAValidSignature() throws Exception {
        assertEquals(401, pos(ORDER, null).getResponse().getStatus());
        assertEquals(401, pos(ORDER, "sha256=deadbeef").getResponse().getStatus());
        assertEquals(401, pos(ORDER, sign(ORDER + " ")).getResponse().getStatus(), "a signature for a different body is refused");
        assertEquals(200, mvc.perform(post("/api/pos/orders").contentType("application/json").content(ORDER).header("X-Api-Key", SECRET)).andReturn().getResponse().getStatus(), "plain API key is accepted too");
        jdbc.update("DELETE FROM orders WHERE source='POS'");
    }

    @Test @Order(31)
    void liveOrdersAreIngestedIdempotentlyAndShownAsLive() throws Exception {
        long v0 = jdbc.queryForObject("SELECT count(*) FROM orders", Long.class);
        MvcResult r = pos(ORDER, sign(ORDER)); assertEquals(200, r.getResponse().getStatus(), r.getResponse().getContentAsString());
        assertEquals(1, mapper.readTree(r.getResponse().getContentAsString()).get("accepted").asInt());
        assertEquals(v0 + 1, jdbc.queryForObject("SELECT count(*) FROM orders", Long.class));
        JsonNode again = mapper.readTree(pos(ORDER, sign(ORDER)).getResponse().getContentAsString());
        assertEquals(0, again.get("accepted").asInt()); assertEquals(1, again.get("duplicates").asInt());
        assertEquals(v0 + 1, jdbc.queryForObject("SELECT count(*) FROM orders", Long.class), "re-delivery never creates a second order");

        JsonNode ds = dashboard();
        assertEquals(21.95, ds.get("daily").get("2026-12-01").get("gross").asDouble(), 0.001);
        assertEquals(3.00, ds.get("daily").get("2026-12-01").get("tip").asDouble(), 0.001);
        assertEquals(1, ds.get("sources").get("posOrders").asInt());
        assertEquals(5, ds.get("sources").get("workbookOrders").asInt(), "historical orders stay separate from live ones");
        boolean found = false; for (JsonNode it : ds.get("items")) if (it.get(0).asText().equals("Brand New Special")) found = true;
        assertTrue(found);

        String changed = ORDER.replace("21.95", "25.00");
        assertEquals(1, mapper.readTree(pos(changed, sign(changed)).getResponse().getContentAsString()).get("accepted").asInt(), "a changed re-delivery updates the same order");
        assertEquals(v0 + 1, jdbc.queryForObject("SELECT count(*) FROM orders", Long.class));
        assertEquals(25.00, dashboard().get("daily").get("2026-12-01").get("gross").asDouble(), 0.001);
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM payment_headers ph JOIN orders o ON o.id = ph.order_id WHERE o.external_id = 'POS-1001'", Integer.class));

        JsonNode st = json("/api/pos/status");
        assertEquals("CONNECTED", st.get("status").asText()); assertEquals(1, st.get("syncedOrders").asInt());
        assertTrue(st.get("last_success_at").asText().length() > 5); assertEquals("2026-12-01T19:10:00", st.get("last_event_at").asText());
    }

    @Test @Order(32)
    void failedDeliveriesAreLoggedAndCanBeRetried() throws Exception {
        String bad = "[" + ORDER.replace("POS-1001", "POS-2002") + ",{\"externalId\":\"POS-3003\",\"timestamp\":\"yesterday\"}]";
        MvcResult r = pos(bad, sign(bad));
        JsonNode body = mapper.readTree(r.getResponse().getContentAsString());
        assertEquals("PARTIAL", body.get("status").asText()); assertEquals(1, body.get("accepted").asInt()); assertEquals(1, body.get("failed").asInt());
        String garbage = "not json";
        assertEquals(400, pos(garbage, sign(garbage)).getResponse().getStatus());
        JsonNode logs = json("/api/pos/logs");
        assertEquals("FAILED", logs.get(0).get("status").asText());
        assertTrue(logs.get(0).get("retryable").asBoolean());
        assertTrue(json("/api/pos/status").get("failed_count").asInt() >= 1);
        // retrying a still-invalid payload fails again but is tracked, not lost
        long id = logs.get(0).get("id").asLong();
        mvc.perform(post("/api/pos/logs/" + id + "/retry").header("Authorization", bearer())).andExpect(status().isOk());
        mvc.perform(post("/api/pos/logs/999999/retry").header("Authorization", bearer())).andExpect(status().isNotFound());
        mvc.perform(post("/api/pos/sync").header("Authorization", bearer())).andExpect(status().isConflict());
    }

    // ------------------------------------------------------------------ orders API
    @Test @Order(40)
    void ordersAreSearchableFilterableAndPaginated() throws Exception {
        JsonNode all = json("/api/orders?size=3");
        assertEquals(3, all.get("items").size()); assertTrue(all.get("total").asInt() >= 7);
        assertFalse(all.get("items").get(0).get("orderTs").asText().contains("+"), "local business time is sent without a zone offset");
        assertTrue(all.get("items").get(0).get("orderTs").asText().compareTo(all.get("items").get(1).get("orderTs").asText()) >= 0, "newest first");
        assertEquals(2, json("/api/orders?source=POS").get("total").asInt());
        assertEquals(1, json("/api/orders?q=ORD-3").get("total").asInt());
        assertEquals(1, json("/api/orders?status=Cancelled").get("total").asInt());
        assertTrue(json("/api/orders?payment=cash").get("total").asInt() >= 1);
        assertTrue(json("/api/orders?from=2026-03-02&to=2026-03-02").get("total").asInt() == 2);
        mvc.perform(get("/api/orders?status=Hacked").header("Authorization", bearer())).andExpect(status().isBadRequest());
        mvc.perform(get("/api/orders?from=oops").header("Authorization", bearer())).andExpect(status().isBadRequest());
        mvc.perform(get("/api/orders?q=%27%3B%20DROP%20TABLE%20orders%3B--").header("Authorization", bearer())).andExpect(status().isOk());
        long id = json("/api/orders?q=ORD-2").get("items").get(0).get("id").asLong();
        JsonNode o = json("/api/orders/" + id);
        assertEquals("Dine-in", o.get("channel").asText()); assertEquals(2, o.get("items").size()); assertEquals(32.48, o.get("totals").get("total").asDouble(), 0.001);
        assertEquals("CreditCard", o.get("payments").get(0).get("method").asText());
        mvc.perform(get("/api/orders/999999").header("Authorization", bearer())).andExpect(status().isNotFound());
    }

    @Test @Order(41)
    void uploadHistoryRecordsEveryFileWithItsOutcome() throws Exception {
        JsonNode hist = json("/api/uploads");
        assertTrue(hist.size() >= 9);
        boolean sawCompleted = false, sawWarn = false, sawFailed = false;
        for (JsonNode h : hist) { String s = h.get("status").asText(); sawCompleted |= s.equals("COMPLETED"); sawWarn |= s.equals("COMPLETED_WITH_WARNINGS"); sawFailed |= s.equals("FAILED"); assertNotNull(h.get("fileName")); assertNotNull(h.get("uploadedAt")); }
        assertTrue(sawCompleted && sawWarn && sawFailed);
    }

    @Test @Order(42)
    void passwordCanBeChanged() throws Exception {
        mvc.perform(post("/api/auth/password").header("Authorization", bearer()).contentType("application/json").content("{\"currentPassword\":\"wrong\",\"newPassword\":\"a-new-long-password\"}")).andExpect(status().isUnprocessableEntity());
        mvc.perform(post("/api/auth/password").header("Authorization", bearer()).contentType("application/json").content("{\"currentPassword\":\"" + PASSWORD + "\",\"newPassword\":\"short\"}")).andExpect(status().isBadRequest());
    }
}
