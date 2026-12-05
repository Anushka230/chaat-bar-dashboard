package com.chaatbar.dashboard;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Tip selection at checkout: percent and custom tips are calculated on the server, saved on the payment, validated, and never added to sales. */
@SpringBootTest
@AutoConfigureMockMvc
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class OnlineTipTest {
    static final String BASE = System.getenv().getOrDefault("TEST_DB_URL", "jdbc:postgresql://localhost:5434/chaatbar_test"),
            USER = System.getenv().getOrDefault("TEST_DB_USER", "chaatbar"), PASSWORD = System.getenv().getOrDefault("TEST_DB_PASSWORD", "");
    static final String DB_URL;
    static {
        DB_URL = BASE.substring(0, BASE.lastIndexOf('/') + 1) + "chaatbar_test_tips";
        try (var c = java.sql.DriverManager.getConnection(BASE, USER, PASSWORD); var st = c.createStatement()) { st.execute("DROP DATABASE IF EXISTS chaatbar_test_tips WITH (FORCE)"); st.execute("CREATE DATABASE chaatbar_test_tips"); }
        catch (Exception e) { throw new IllegalStateException(e); }
    }
    static final String EMAIL = "owner@tips.test", PW = "correct-horse-battery";

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", () -> DB_URL); r.add("spring.datasource.username", () -> USER); r.add("spring.datasource.password", () -> PASSWORD);
        r.add("app.jwt-secret", () -> "tips-test-jwt-secret-that-is-long-enough-0123456789");
        r.add("app.owner-email", () -> EMAIL); r.add("app.owner-password", () -> PW); r.add("app.ocr-enabled", () -> "false"); r.add("app.sync-interval-ms", () -> "3600000");
    }

    @Autowired MockMvc mvc; @Autowired ObjectMapper mapper; @Autowired JdbcTemplate jdbc;
    static String token; static long chai, puri; static int ip = 10;

    private String bearer() throws Exception {
        if (token == null) token = mapper.readTree(mvc.perform(post("/api/auth/login").contentType("application/json").content("{\"email\":\"" + EMAIL + "\",\"password\":\"" + PW + "\"}")).andExpect(status().isOk()).andReturn().getResponse().getContentAsString()).get("token").asText();
        return "Bearer " + token;
    }
    /** 2 x Chai 2.50 + 1 x Pani Puri 7.99: subtotal 12.99, tax 1.07, total 14.06. */
    private String body(String pay, String tipExtra) { return "{\"name\":\"Asha\",\"fulfilment\":\"Pickup\",\"payment\":\"" + pay + "\"" + tipExtra + ",\"items\":[{\"productId\":" + chai + ",\"qty\":2},{\"productId\":" + puri + ",\"qty\":1}]}"; }
    private JsonNode place(String pay, String tipExtra, int expect) throws Exception {
        String r = mvc.perform(post("/api/shop/orders").header("X-Forwarded-For", "10.1.0." + (ip++)).contentType("application/json").content(body(pay, tipExtra))).andExpect(status().is(expect)).andReturn().getResponse().getContentAsString();
        return mapper.readTree(r);
    }
    private static void money(String expected, JsonNode v) { assertEquals(0, new BigDecimal(expected).compareTo(v.decimalValue()), "expected " + expected + " but was " + v); }

    @Test @Order(1) void percentTipsAreWorkedOutOnTheSubtotalAndSavedOnThePayment() throws Exception {
        jdbc.update("INSERT INTO products(name, category, unit_price) VALUES ('Chai', 'Drinks', 2.50), ('Pani Puri', 'Chaat', 7.99)");
        chai = jdbc.queryForObject("SELECT id FROM products WHERE name='Chai'", Long.class); puri = jdbc.queryForObject("SELECT id FROM products WHERE name='Pani Puri'", Long.class);
        String[][] cases = {{"", "0.00", "14.06"}, {",\"tipMode\":\"none\"", "0.00", "14.06"}, {",\"tipMode\":\"5\"", "0.65", "14.71"}, {",\"tipMode\":\"10\"", "1.30", "15.36"}, {",\"tipMode\":\"15\"", "1.95", "16.01"}};
        for (String[] c : cases) { JsonNode o = place("online", c[0], 201); money(c[1], o.get("tip")); money("14.06", o.get("total")); money(c[2], o.get("payable")); }
        // the tip sits on the card payment row, the payment amount and the order total stay tip-free
        List<Map<String, Object>> pay = jdbc.queryForList("SELECT d.tip_amount, d.amount, d.method_group, h.total_amount FROM payment_details d JOIN payment_headers h ON h.id = d.payment_header_id JOIN orders o ON o.id = h.order_id WHERE o.source='WEB' ORDER BY d.tip_amount");
        assertEquals(5, pay.size());
        for (Map<String, Object> p : pay) { assertEquals("card", p.get("method_group")); assertEquals(0, new BigDecimal("14.06").compareTo((BigDecimal) p.get("amount"))); assertEquals(0, new BigDecimal("14.06").compareTo((BigDecimal) p.get("total_amount"))); }
        assertEquals(List.of("0.00", "0.00", "0.65", "1.30", "1.95"), pay.stream().map(p -> ((BigDecimal) p.get("tip_amount")).toPlainString()).toList());
    }

    @Test @Order(2) void customTipIsAcceptedWhenValidAndRefusedOtherwise() throws Exception {
        JsonNode ok = place("online", ",\"tipMode\":\"custom\",\"tipAmount\":3.00", 201); money("3.00", ok.get("tip")); money("17.06", ok.get("payable")); assertEquals("custom", ok.get("tipChoice").asText());
        place("online", ",\"tipMode\":\"custom\",\"tipAmount\":0", 201);                  // an explicit zero is fine
        place("online", ",\"tipMode\":\"custom\",\"tipAmount\":-1", 400);                // negative
        place("online", ",\"tipMode\":\"custom\",\"tipAmount\":2.505", 400);            // more than 2 decimals
        place("online", ",\"tipMode\":\"custom\",\"tipAmount\":500.01", 400);           // over the limit
        place("online", ",\"tipMode\":\"custom\"", 400);                                     // custom without an amount
        place("online", ",\"tipMode\":\"20\"", 400);                                         // not one of the offered options
        place("online", ",\"tipMode\":\"abc\"", 400);
        assertEquals(7, jdbc.queryForObject("SELECT count(*) FROM orders WHERE source='WEB'", Integer.class), "refused orders save nothing");
    }

    @Test @Order(3) void cashTipOnAPayAtCounterOrderIsSavedWhenTheOwnerSettlesIt() throws Exception {
        JsonNode o = place("pickup", ",\"tipMode\":\"15\"", 201); assertEquals("New", o.get("status").asText()); money("1.95", o.get("tip"));
        long id = jdbc.queryForObject("SELECT id FROM orders WHERE order_no = ?", Long.class, o.get("orderNo").asText());
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM payment_details d JOIN payment_headers h ON h.id=d.payment_header_id WHERE h.order_id=?", Integer.class, id), "no payment yet, so no tip is recorded or counted");
        JsonNode before = mapper.readTree(mvc.perform(get("/api/tips").header("Authorization", bearer())).andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        money("6.90", before.get("totals").get("tips"));       // 0.65 + 1.30 + 1.95 + 3.00 (the custom 0 adds nothing; the open order is not counted yet)
        mvc.perform(post("/api/online-sales/" + id + "/paid").header("Authorization", bearer())).andExpect(status().isOk());
        Map<String, Object> p = jdbc.queryForMap("SELECT d.method, d.method_group, d.amount, d.tip_amount FROM payment_details d JOIN payment_headers h ON h.id=d.payment_header_id WHERE h.order_id=?", id);
        assertEquals("cash", p.get("method_group")); assertEquals(0, new BigDecimal("14.06").compareTo((BigDecimal) p.get("amount"))); assertEquals(0, new BigDecimal("1.95").compareTo((BigDecimal) p.get("tip_amount")));
    }

    @Test @Order(4) void tipsAreReportedSeparatelyAndNeverCountedAsSales() throws Exception {
        JsonNode t = mapper.readTree(mvc.perform(get("/api/tips").header("Authorization", bearer())).andReturn().getResponse().getContentAsString());
        BigDecimal tipSum = jdbc.queryForObject("SELECT coalesce(sum(d.tip_amount),0) FROM payment_details d JOIN payment_headers h ON h.id=d.payment_header_id JOIN orders o ON o.id=h.order_id WHERE o.status='Paid'", BigDecimal.class);
        BigDecimal salesSum = jdbc.queryForObject("SELECT sum(h.total_amount) FROM payment_headers h JOIN orders o ON o.id=h.order_id WHERE o.status='Paid'", BigDecimal.class);
        assertEquals(0, tipSum.compareTo(t.get("totals").get("tips").decimalValue()));
        assertEquals(0, salesSum.compareTo(t.get("totals").get("sales").decimalValue()), "sales are bill + tax only");
        // the main dashboard agrees: revenue (gross) excludes tips, tips are their own figure
        JsonNode ds = mapper.readTree(mvc.perform(get("/api/dashboard").header("Authorization", bearer())).andReturn().getResponse().getContentAsString());
        double gross = 0, tip = 0; for (JsonNode d : ds.get("daily")) { gross += d.get("gross").asDouble(); tip += d.get("tip").asDouble(); }
        assertEquals(salesSum.doubleValue(), gross, 0.001); assertEquals(tipSum.doubleValue(), tip, 0.001);
        assertTrue(tipSum.signum() > 0);
        // the online-sales page: revenue excludes tips, tips are listed on their own
        JsonNode os = mapper.readTree(mvc.perform(get("/api/online-sales").header("Authorization", bearer())).andReturn().getResponse().getContentAsString());
        assertEquals(0, salesSum.compareTo(os.get("totals").get("revenue").decimalValue()));
        assertEquals(0, tipSum.compareTo(os.get("totals").get("tips").decimalValue()));
    }
}
