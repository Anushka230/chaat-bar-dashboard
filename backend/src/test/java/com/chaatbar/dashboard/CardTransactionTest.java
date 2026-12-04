package com.chaatbar.dashboard;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.usermodel.CreationHelper;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import java.io.ByteArrayOutputStream;
import java.time.LocalDateTime;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** The card processor's report: every valid transaction is imported once, with original values, masked card numbers, no duplicates, and no effect on sales or payments. */
@SpringBootTest
@AutoConfigureMockMvc
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class CardTransactionTest {
    static final String BASE = System.getenv().getOrDefault("TEST_DB_URL", "jdbc:postgresql://localhost:5434/chaatbar_test"),
            USER = System.getenv().getOrDefault("TEST_DB_USER", "chaatbar"), PASSWORD = System.getenv().getOrDefault("TEST_DB_PASSWORD", "");
    static final String DB_URL;
    static {   // its own database, so this class cannot disturb (or be disturbed by) the other integration tests
        DB_URL = BASE.substring(0, BASE.lastIndexOf('/') + 1) + "chaatbar_test_cards";
        try (var c = java.sql.DriverManager.getConnection(BASE, USER, PASSWORD); var st = c.createStatement()) { st.execute("DROP DATABASE IF EXISTS chaatbar_test_cards WITH (FORCE)"); st.execute("CREATE DATABASE chaatbar_test_cards"); }
        catch (Exception e) { throw new IllegalStateException(e); }
    }
    static final String EMAIL = "owner@cards.test", PW = "correct-horse-battery";

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", () -> DB_URL); r.add("spring.datasource.username", () -> USER); r.add("spring.datasource.password", () -> PASSWORD);
        r.add("app.jwt-secret", () -> "cards-test-jwt-secret-that-is-long-enough-0123456");
        r.add("app.owner-email", () -> EMAIL); r.add("app.owner-password", () -> PW); r.add("app.ocr-enabled", () -> "false"); r.add("app.sync-interval-ms", () -> "3600000");
    }

    @Autowired MockMvc mvc; @Autowired ObjectMapper mapper; @Autowired JdbcTemplate jdbc;
    static String token;

    private String bearer() throws Exception {
        if (token == null) token = mapper.readTree(mvc.perform(post("/api/auth/login").contentType("application/json").content("{\"email\":\"" + EMAIL + "\",\"password\":\"" + PW + "\"}")).andExpect(status().isOk()).andReturn().getResponse().getContentAsString()).get("token").asText();
        return "Bearer " + token;
    }
    private JsonNode json(String url) throws Exception { return mapper.readTree(mvc.perform(get(url).header("Authorization", bearer())).andExpect(status().isOk()).andReturn().getResponse().getContentAsString()); }
    private JsonNode upload(byte[] bytes) throws Exception {
        JsonNode r = mapper.readTree(mvc.perform(multipart("/api/uploads").file(new MockMultipartFile("file", "cards.xlsx", "application/octet-stream", bytes)).header("Authorization", bearer())).andExpect(status().isAccepted()).andReturn().getResponse().getContentAsString());
        for (int i = 0; i < 300; i++) { JsonNode u = json("/api/uploads/" + r.get("id").asLong()); String s = u.get("status").asText(); if (!s.equals("UPLOADED") && !s.equals("PROCESSING")) return u; Thread.sleep(100); }
        fail("upload did not finish"); return null;
    }

    /** Same layout as the processor's "Merchant Report with Details": a summary sheet, then "Full Card Trans Data" with the header on row 1. All values are invented. */
    static byte[] report(Object[][] rows) throws Exception {
        try (XSSFWorkbook wb = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            wb.createSheet("TLReport_TransactionDetails_000").createRow(0).createCell(0).setCellValue("Merchant Report with Details");
            Sheet s = wb.createSheet("Full Card Trans Data"); CreationHelper ch = wb.getCreationHelper(); CellStyle ds = wb.createCellStyle(); ds.setDataFormat(ch.createDataFormat().getFormat("yyyy-mm-dd hh:mm:ss"));
            String[] h = {"Detail #", "Cardholder Number", "Tokenized", "Tran Date", "Tran Amt", "Auth Code", "Tran Ref #", "Entry Mode", "Terminal ID", "Auth Amt", "Auth Date", "Network ID", "Voided", "Input Method"};
            Row hr = s.createRow(0); for (int i = 0; i < h.length; i++) hr.createCell(i).setCellValue(h[i]);
            for (int i = 0; i < rows.length; i++) {
                Row r = s.createRow(i + 1); Object[] v = rows[i];                         // detail, card, date, amount, auth, ref, entry, voided
                r.createCell(0).setCellValue(String.valueOf(v[0])); r.createCell(1).setCellValue((String) v[1]); r.createCell(2).setCellValue("N");
                r.createCell(3).setCellValue((LocalDateTime) v[2]); r.getCell(3).setCellStyle(ds); r.createCell(4).setCellValue((Double) v[3]); r.createCell(5).setCellValue((String) v[4]);
                r.createCell(6).setCellValue((String) v[5]); r.createCell(7).setCellValue((String) v[6]); r.createCell(8).setCellValue("****0001"); r.createCell(9).setCellValue((Double) v[3]);
                r.createCell(10).setCellValue((LocalDateTime) v[2]); r.getCell(10).setCellStyle(ds); r.createCell(12).setCellValue((String) v[7]); r.createCell(13).setCellValue("Chip");
            }
            wb.write(out); return out.toByteArray();
        }
    }
    static final LocalDateTime D1 = LocalDateTime.of(2026, 1, 5, 0, 0), D2 = LocalDateTime.of(2026, 1, 6, 0, 0);
    /** 13 invented lines. Row 2 is a FULL card number (must be masked), row 5 is voided, row 6 repeats row 1 exactly, rows 11-13 are ordinary rows. */
    static Object[][] rows() {
        return new Object[][]{
                {1, "411111......1111", D1, 12.50, "AUTH01", "*******0001", "Chip Read", "N"},
                {2, "4111111111111111", D2, 7.25, "AUTH02", "*******0002", "Chip Read", "N"},
                {1, "555555......4444", D2, 30.00, "AUTH03", "*******0003", "Manual Key Entry", "N"},
                {3, "555555......4444", D2, 5.00, "AUTH04", "*******0004", "Proximity Payment Using VSDC Chip Data Rules", "N"},
                {2, "601100......9999", D1, 9.99, "AUTH05", "*******0005", "Chip Read", "Y"},
                {1, "411111......1111", D1, 12.50, "AUTH01", "*******0001", "Chip Read", "N"},
                {4, "371449......0005", D1, 1.10, "AUTH07", "*******0007", "Swiped", "N"},
                {5, "371449......0005", D1, 2.20, "AUTH08", "*******0008", "Swiped", "N"},
                {6, "371449......0005", D2, 3.30, "AUTH09", "*******0009", "Swiped", "N"},
                {7, "371449......0005", D2, 4.40, "AUTH10", "*******0010", "Swiped", "N"},
                {8, "999999......0000", D2, 111.11, "AUTH11", "*******0011", "Chip Read", "N"},
                {9, "999999......0000", D2, 222.22, "AUTH12", "*******0012", "Chip Read", "N"},
                {10, "999999......0000", D2, 333.33, "AUTH13", "*******0013", "Chip Read", "N"}};
    }

    @Test @Order(1)
    void salesAreLoadedFirstSoWeCanProveTheyDoNotChange() throws Exception {
        JsonNode u = upload(TestSupport.baseline());
        assertEquals("COMPLETED", u.get("status").asText(), u.toString());
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM card_transactions", Integer.class));
    }

    static String dashBefore; static int ordersBefore, paymentsBefore;

    @Test @Order(2)
    void everyValidTransactionIsImportedOnceAndTheRepeatedLineIsSkipped() throws Exception {
        dashBefore = json("/api/dashboard").toString(); ordersBefore = jdbc.queryForObject("SELECT count(*) FROM orders", Integer.class); paymentsBefore = jdbc.queryForObject("SELECT count(*) FROM payment_details", Integer.class);
        JsonNode u = upload(report(rows()));
        assertEquals("COMPLETED", u.get("status").asText(), u.toString());
        assertEquals(12, u.get("imported").asInt()); assertEquals(1, u.get("skipped").asInt(), "row 6 repeats row 1");
        assertEquals(12, jdbc.queryForObject("SELECT count(*) FROM card_transactions", Integer.class));
        assertEquals(3, jdbc.queryForObject("SELECT count(*) FROM card_transactions WHERE auth_code IN ('AUTH11','AUTH12','AUTH13')", Integer.class), "rows 11-13 are imported too");
    }

    @Test @Order(3)
    void originalValuesArePreservedAndCardNumbersStayMasked() throws Exception {
        JsonNode list = json("/api/card-transactions");
        assertEquals(12, list.get("items").size()); assertEquals(12, list.get("count").asInt());
        JsonNode r3 = null, r5 = null, r2 = null;
        for (JsonNode i : list.get("items")) { switch (i.get("authCode").asText()) { case "AUTH03" -> r3 = i; case "AUTH05" -> r5 = i; case "AUTH02" -> r2 = i; default -> { } } }
        assertEquals("555555......4444", r3.get("cardNumber").asText()); assertEquals(30.00, r3.get("amount").asDouble(), 0.0); assertEquals("2026-01-06", r3.get("date").asText());
        assertEquals("*******0003", r3.get("referenceNumber").asText()); assertEquals("Manual Key Entry", r3.get("entryMode").asText()); assertEquals("****0001", r3.get("terminalId").asText()); assertEquals(30.00, r3.get("authAmount").asDouble(), 0.0);
        assertEquals(1, r3.get("transactionId").asInt()); assertEquals("Authorized", r3.get("status").asText());
        assertEquals("Voided", r5.get("status").asText()); assertTrue(r5.get("voided").asBoolean());
        assertEquals("411111......1111", r2.get("cardNumber").asText(), "a full number in the file was masked before storing");
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM card_transactions WHERE card_number ~ '^[0-9]{13,19}$'", Integer.class));
        assertThrows(DataIntegrityViolationException.class, () -> jdbc.update("INSERT INTO card_transactions(card_number, tran_date, amount, row_key) VALUES ('4111111111111111', current_date, 1, 'x')"), "the database itself refuses a full card number");
        assertFalse(list.toString().matches(".*\\d{13,19}.*"), "no full card number anywhere in the API response");
    }

    @Test @Order(4)
    void totalsTreatVoidedCorrectlyAndSayAuthorizedNotSettled() throws Exception {
        JsonNode list = json("/api/card-transactions");
        assertEquals(1, list.get("voidedCount").asInt());
        assertEquals(12.50 + 7.25 + 30.00 + 5.00 + 1.10 + 2.20 + 3.30 + 4.40 + 111.11 + 222.22 + 333.33, list.get("authorizedTotal").asDouble(), 0.001, "voided 9.99 is excluded");
    }

    @Test @Order(5)
    void uploadingTheSameReportAgainCreatesNoDuplicates() throws Exception {
        JsonNode u = upload(report(rows()));
        assertEquals("COMPLETED", u.get("status").asText());
        assertEquals(0, u.get("imported").asInt()); assertEquals(13, u.get("skipped").asInt());
        assertEquals(12, jdbc.queryForObject("SELECT count(*) FROM card_transactions", Integer.class));
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM card_transactions WHERE auth_code = 'AUTH01'", Integer.class), "an identical line is the same transaction, shown once");
        JsonNode page = json("/api/card-transactions?size=5&page=2&q=AUTH");
        assertEquals(2, page.get("items").size(), "12 rows in pages of 5: the last page holds 2"); assertEquals(12, page.get("count").asInt());
        assertEquals(1, json("/api/card-transactions?q=AUTH07").get("items").size());
        assertEquals(12, jdbc.queryForObject("SELECT count(*) FROM card_transaction_links", Integer.class), "one stored mapping row per card transaction, none doubled by the re-upload");
        int sum = 0; for (String m : new String[]{"unique", "ambiguous", "none"}) sum += json("/api/card-transactions?size=100&match=" + m).get("count").asInt();
        assertEquals(12, sum, "every transaction has exactly one match type");
        assertEquals(4, jdbc.queryForObject("SELECT count(DISTINCT l.visits * 1000 + c.id) FILTER (WHERE l.visits >= 2) FROM card_transaction_links l JOIN card_transactions c ON c.id = l.card_transaction_id WHERE c.card_number = '371449......0005'", Integer.class), "stored visit count is on every row of the returning card");
        JsonNode all = json("/api/card-transactions?size=100"); int prevDay = Integer.MAX_VALUE, prevNo = 0;
        for (JsonNode i : all.get("items")) {   // newest day first, and inside a day the processor's Detail # runs 1, 2, 3...
            int day = Integer.parseInt(i.get("date").asText().replace("-", "")), no = i.get("transactionId").asInt();
            assertTrue(day < prevDay || no >= prevNo, "Detail # ascending within a day"); prevDay = day; prevNo = no;
        }
        JsonNode rep = json("/api/card-transactions?loyalty=repeat&size=100");
        assertEquals(11, rep.get("count").asInt(), "4 returning cards: 2 + 2 + 4 + 3 transactions"); assertEquals(4, rep.get("repeatCards").asInt());
        for (JsonNode i : rep.get("items")) assertTrue(i.get("visits").asInt() >= 2 && !i.get("loyalty").asText().equals("New"));
        assertEquals("Repeat", json("/api/card-transactions?q=AUTH07").get("items").get(0).get("loyalty").asText(), "4 visits is Repeat, not Loyal");
        assertTrue(page.get("items").get(0).has("posMatches"), "every row says how many POS card payments share its date and amount");
    }

    @Test @Order(6)
    void salesAndPaymentsAreUntouched() throws Exception {
        assertEquals(dashBefore, json("/api/dashboard").toString(), "dashboard analytics are byte-for-byte unchanged");
        assertEquals(ordersBefore, jdbc.queryForObject("SELECT count(*) FROM orders", Integer.class));
        assertEquals(paymentsBefore, jdbc.queryForObject("SELECT count(*) FROM payment_details", Integer.class));
    }

    @Test @Order(7)
    void detailEndpointAndAccessRules() throws Exception {
        long id = json("/api/card-transactions").get("items").get(0).get("id").asLong();
        JsonNode d = json("/api/card-transactions/" + id);
        assertTrue(d.has("authCode") && d.has("referenceNumber") && d.has("networkId") && d.has("inputMethod") && d.has("authDate"));
        assertEquals(404, mvc.perform(get("/api/card-transactions/999999").header("Authorization", bearer())).andReturn().getResponse().getStatus());
        assertEquals(401, mvc.perform(get("/api/card-transactions")).andReturn().getResponse().getStatus());
    }

    @Test @Order(8)
    void aFileWithoutCardsIsRejectedClearly() throws Exception {
        JsonNode u = upload(report(new Object[][]{}));
        assertEquals("FAILED", u.get("status").asText()); assertTrue(u.get("message").asText().contains("No card transactions"));
    }
}
