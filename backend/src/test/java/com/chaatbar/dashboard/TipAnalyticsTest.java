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
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.time.LocalDateTime;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Tip analytics over Excel-imported and POS-fed payments: totals, averages, method breakdown, date filtering, and tips never counted as sales. */
@SpringBootTest
@AutoConfigureMockMvc
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class TipAnalyticsTest {
    static final String BASE = System.getenv().getOrDefault("TEST_DB_URL", "jdbc:postgresql://localhost:5434/chaatbar_test"),
            USER = System.getenv().getOrDefault("TEST_DB_USER", "chaatbar"), PASSWORD = System.getenv().getOrDefault("TEST_DB_PASSWORD", "");
    static final String DB_URL;
    static {   // its own database, so this class cannot disturb (or be disturbed by) the other integration tests
        DB_URL = BASE.substring(0, BASE.lastIndexOf('/') + 1) + "chaatbar_test_tipan";
        try (var c = java.sql.DriverManager.getConnection(BASE, USER, PASSWORD); var st = c.createStatement()) { st.execute("DROP DATABASE IF EXISTS chaatbar_test_tipan WITH (FORCE)"); st.execute("CREATE DATABASE chaatbar_test_tipan"); }
        catch (Exception e) { throw new IllegalStateException(e); }
    }
    static final String EMAIL = "owner@tipan.test", PW = "correct-horse-battery";

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", () -> DB_URL); r.add("spring.datasource.username", () -> USER); r.add("spring.datasource.password", () -> PASSWORD);
        r.add("app.jwt-secret", () -> "tipan-test-jwt-secret-that-is-long-enough-0123456");
        r.add("app.owner-email", () -> EMAIL); r.add("app.owner-password", () -> PW); r.add("app.ocr-enabled", () -> "false"); r.add("app.sync-interval-ms", () -> "3600000");
    }

    @Autowired com.chaatbar.dashboard.pos.OrderIngestService pos; @Autowired MockMvc mvc; @Autowired ObjectMapper mapper; @Autowired JdbcTemplate jdbc;
    static String token;

    private String bearer() throws Exception {
        if (token == null) token = mapper.readTree(mvc.perform(post("/api/auth/login").contentType("application/json").content("{\"email\":\"" + EMAIL + "\",\"password\":\"" + PW + "\"}")).andExpect(status().isOk()).andReturn().getResponse().getContentAsString()).get("token").asText();
        return "Bearer " + token;
    }
    private JsonNode json(String url) throws Exception { return mapper.readTree(mvc.perform(get(url).header("Authorization", bearer())).andExpect(status().isOk()).andReturn().getResponse().getContentAsString()); }
    private JsonNode upload(byte[] bytes) throws Exception {
        JsonNode r = mapper.readTree(mvc.perform(multipart("/api/uploads").file(new MockMultipartFile("file", "tips.xlsx", "application/octet-stream", bytes)).header("Authorization", bearer())).andExpect(status().isAccepted()).andReturn().getResponse().getContentAsString());
        for (int i = 0; i < 300; i++) { JsonNode u = json("/api/uploads/" + r.get("id").asLong()); String s = u.get("status").asText(); if (!s.equals("UPLOADED") && !s.equals("PROCESSING")) return u; Thread.sleep(100); }
        fail("upload did not finish"); return null;
    }

    static TestSupport.Order o(long gid, LocalDateTime ts, String status) { return new TestSupport.Order(gid, ts, "Fast Sale", status, 0, "Cancelled".equals(status) ? "Mistake" : null); }
    static byte[] workbook() throws Exception {
        LocalDateTime m = LocalDateTime.of(2026, 3, 2, 12, 30), a = LocalDateTime.of(2026, 4, 10, 13, 0);
        return TestSupport.workbook(
                List.of(o(1, m, "Paid"), o(2, m.plusHours(7), "Paid"), o(3, a, "Paid"), o(4, a.plusHours(1), "Paid"), o(5, a.plusDays(1), "Cancelled"), o(6, a.plusDays(1), "New")),
                List.of(new TestSupport.Line(11, 1, 1, 1, 20.00), new TestSupport.Line(12, 2, 1, 1, 30.00), new TestSupport.Line(13, 3, 1, 1, 10.00), new TestSupport.Line(14, 4, 1, 1, 8.00), new TestSupport.Line(15, 5, 1, 1, 5.00), new TestSupport.Line(16, 6, 1, 1, 5.00)),
                List.of(new TestSupport.PayH(21, 1, 20.00, 1.65, 21.65), new TestSupport.PayH(22, 2, 30.00, 2.48, 32.48), new TestSupport.PayH(23, 3, 10.00, 0.83, 10.83), new TestSupport.PayH(24, 4, 8.00, 0.66, 8.66),
                        new TestSupport.PayH(25, 5, 5.00, 0.41, 5.41), new TestSupport.PayH(26, 6, 5.00, 0.41, 5.41)),
                // order 1: cash tip 2.00 · order 2: card tip 5.00 · order 3: card tip 0.50 · order 4: cash, no tip · cancelled and open orders carry tips that must be ignored
                List.of(new TestSupport.PayD(31, 21, "Cash", 25.00, 3.35, 2.00), new TestSupport.PayD(32, 22, "CreditCard", 32.48, 0, 5.00), new TestSupport.PayD(33, 23, "CreditCard", 10.83, 0, 0.50),
                        new TestSupport.PayD(34, 24, "Cash", 8.66, 0, 0), new TestSupport.PayD(35, 25, "CreditCard", 5.41, 0, 9.00), new TestSupport.PayD(36, 26, "CreditCard", 5.41, 0, 4.00)), false);
    }
    private static void eq(String expected, JsonNode v) { assertEquals(0, new BigDecimal(expected).compareTo(v.decimalValue()), "expected " + expected + " but was " + v); }
    private JsonNode tips(String query) throws Exception { return json("/api/tips" + query); }

    @Test @Order(1) void totalsAverageAndMethodBreakdown() throws Exception {
        JsonNode u = upload(workbook()); assertEquals("COMPLETED", u.get("status").asText(), u.toString());
        JsonNode t = tips("").get("totals");
        assertEquals(4, t.get("orders").asInt(), "only paid orders count");
        assertEquals(3, t.get("tipped").asInt());
        eq("7.50", t.get("tips")); eq("73.62", t.get("sales")); eq("68.00", t.get("net"));
        eq("1.88", t.get("avgPerOrder")); eq("2.50", t.get("avgWhenTipped")); eq("5.00", t.get("largest"));
        assertEquals(0.75, t.get("tippedShare").asDouble(), 0.0001); assertEquals(7.5 / 68, t.get("tipRateOfNet").asDouble(), 0.0001);
        JsonNode by = tips("").get("byMethod"); assertEquals(2, by.size());
        JsonNode card = by.get(0), cash = by.get(1);          // ordered by tips, card first
        assertEquals("card", card.get("group").asText()); eq("5.50", card.get("tips")); assertEquals(2, card.get("tipped").asInt()); eq("2.75", card.get("avgWhenTipped")); eq("43.31", card.get("tendered"));
        assertEquals("cash", cash.get("group").asText()); eq("2.00", cash.get("tips")); assertEquals(1, cash.get("tipped").asInt()); assertEquals(2, cash.get("payments").asInt()); eq("30.31", cash.get("tendered"));
    }

    @Test @Order(2) void dailyMonthlyAndTipRateBreakdowns() throws Exception {
        JsonNode r = tips("");
        assertEquals(2, r.get("byDay").size()); assertEquals("2026-03-02", r.get("byDay").get(0).get("day").asText()); eq("7.00", r.get("byDay").get(0).get("tips")); eq("0.50", r.get("byDay").get(1).get("tips"));
        assertEquals(2, r.get("byMonth").size()); assertEquals("2026-03", r.get("byMonth").get(0).get("month").asText()); eq("7.00", r.get("byMonth").get(0).get("tips"));
        assertEquals("2026-04", r.get("byMonth").get(1).get("month").asText()); assertEquals(2, r.get("byMonth").get(1).get("orders").asInt()); assertEquals(1, r.get("byMonth").get(1).get("tipped").asInt());
        // 0.50 / 10 = 5%, 2 / 20 = 10%, 5 / 30 = 16.7%, and one order with no tip
        List<String> buckets = new java.util.ArrayList<>(); for (JsonNode b : r.get("byRate")) buckets.add(b.get("bucket").asText() + "=" + b.get("orders").asInt());
        assertEquals(List.of("No tip=1", "Under 10%=1", "10% to 14.9%=1", "15% to 19.9%=1"), buckets);
    }

    @Test @Order(3) void dateRangeFiltersEveryFigure() throws Exception {
        eq("7.00", tips("?from=2026-03-01&to=2026-03-31").get("totals").get("tips"));
        eq("0.50", tips("?from=2026-04-01").get("totals").get("tips"));
        eq("7.00", tips("?from=2026-03-02&to=2026-03-02").get("totals").get("tips"));
        JsonNode none = tips("?from=2027-01-01&to=2027-01-31"); eq("0", none.get("totals").get("tips")); assertEquals(0, none.get("totals").get("orders").asInt()); assertEquals(0, none.get("byDay").size());
        mvc.perform(get("/api/tips?from=2026-05-01&to=2026-04-01").header("Authorization", bearer())).andExpect(status().isBadRequest());     // reversed
        mvc.perform(get("/api/tips?from=yesterday").header("Authorization", bearer())).andExpect(status().isBadRequest());
        mvc.perform(get("/api/tips")).andExpect(status().isUnauthorized());
    }

    @Test @Order(4) void tipsAreNotSalesRevenue() throws Exception {
        JsonNode ds = json("/api/dashboard"); double gross = 0, tip = 0;
        for (JsonNode d : ds.get("daily")) { gross += d.get("gross").asDouble(); tip += d.get("tip").asDouble(); }
        assertEquals(73.62, gross, 0.001, "revenue is bill + tax only; the 7.50 of tips is not in it"); assertEquals(7.50, tip, 0.001);
        eq("73.62", tips("").get("totals").get("sales"));
    }

    @Test @Order(5) void reUploadingTheWorkbookDoesNotDoubleCountTips() throws Exception {
        upload(workbook());
        eq("7.50", tips("").get("totals").get("tips")); assertEquals(4, tips("").get("totals").get("orders").asInt());
    }

    @Test @Order(6) void posFeedCashAndCardTipsJoinTheReportAndBadTipsAreRejected() throws Exception {
        var cash = new com.chaatbar.dashboard.pos.PosOrder("P-1", "2026-04-12T18:00:00", "counter", "Paid", new BigDecimal("10.00"), new BigDecimal("0.83"), new BigDecimal("10.83"), new BigDecimal("3.00"), null,
                List.of(new com.chaatbar.dashboard.pos.PosOrder.Pay("Cash", new BigDecimal("10.83"))), List.of(new com.chaatbar.dashboard.pos.PosOrder.Line("Pani Puri", "Chaat", BigDecimal.ONE, new BigDecimal("10.00"), false)));
        var card = new com.chaatbar.dashboard.pos.PosOrder("P-2", "2026-04-12T19:00:00", "counter", "Paid", new BigDecimal("20.00"), new BigDecimal("1.65"), new BigDecimal("21.65"), new BigDecimal("4.00"), null,
                List.of(new com.chaatbar.dashboard.pos.PosOrder.Pay("CreditCard", new BigDecimal("21.65"))), List.of(new com.chaatbar.dashboard.pos.PosOrder.Line("Pani Puri", "Chaat", new BigDecimal("2"), new BigDecimal("10.00"), false)));
        var negative = new com.chaatbar.dashboard.pos.PosOrder("P-3", "2026-04-12T20:00:00", "counter", "Paid", new BigDecimal("5.00"), new BigDecimal("0.41"), new BigDecimal("5.41"), new BigDecimal("-1.00"), null,
                List.of(new com.chaatbar.dashboard.pos.PosOrder.Pay("Cash", new BigDecimal("5.41"))), List.of());
        var res = pos.ingest(List.of(cash, card, negative));
        assertEquals(2, res.accepted()); assertEquals(1, res.failed(), "a negative tip is refused");
        JsonNode r = tips("");
        eq("14.50", r.get("totals").get("tips")); assertEquals(6, r.get("totals").get("orders").asInt());
        for (JsonNode m : r.get("byMethod")) { if (m.get("group").asText().equals("cash")) eq("5.00", m.get("tips")); else eq("9.50", m.get("tips")); }
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM orders WHERE external_id = 'P-3'", Integer.class));
        // sales still exclude every tip: 73.62 + 10.83 + 21.65
        eq("106.10", r.get("totals").get("sales"));
    }
}
