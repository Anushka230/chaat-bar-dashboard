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

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** The online store: public checkout writes real orders into the database, the owner sees the sales, and abuse is refused. */
@SpringBootTest
@AutoConfigureMockMvc
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class OnlineStoreTest {
    static final String BASE = System.getenv().getOrDefault("TEST_DB_URL", "jdbc:postgresql://localhost:5434/chaatbar_test"),
            USER = System.getenv().getOrDefault("TEST_DB_USER", "chaatbar"), PASSWORD = System.getenv().getOrDefault("TEST_DB_PASSWORD", "");
    static final String DB_URL;
    static {
        DB_URL = BASE.substring(0, BASE.lastIndexOf('/') + 1) + "chaatbar_test_shop";
        try (var c = java.sql.DriverManager.getConnection(BASE, USER, PASSWORD); var st = c.createStatement()) { st.execute("DROP DATABASE IF EXISTS chaatbar_test_shop WITH (FORCE)"); st.execute("CREATE DATABASE chaatbar_test_shop"); }
        catch (Exception e) { throw new IllegalStateException(e); }
    }
    static final String EMAIL = "owner@shop.test", PW = "correct-horse-battery";

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", () -> DB_URL); r.add("spring.datasource.username", () -> USER); r.add("spring.datasource.password", () -> PASSWORD);
        r.add("app.jwt-secret", () -> "shop-test-jwt-secret-that-is-long-enough-0123456789");
        r.add("app.owner-email", () -> EMAIL); r.add("app.owner-password", () -> PW); r.add("app.ocr-enabled", () -> "false"); r.add("app.sync-interval-ms", () -> "3600000");
    }

    @Autowired MockMvc mvc; @Autowired ObjectMapper mapper; @Autowired JdbcTemplate jdbc;
    static String token; static long chai, puri;

    private String bearer() throws Exception {
        if (token == null) token = mapper.readTree(mvc.perform(post("/api/auth/login").contentType("application/json").content("{\"email\":\"" + EMAIL + "\",\"password\":\"" + PW + "\"}")).andExpect(status().isOk()).andReturn().getResponse().getContentAsString()).get("token").asText();
        return "Bearer " + token;
    }
    private String order(String ip, String body, int expect) throws Exception {
        return mvc.perform(post("/api/shop/orders").header("X-Forwarded-For", ip).contentType("application/json").content(body)).andExpect(status().is(expect)).andReturn().getResponse().getContentAsString();
    }
    private String body(String name, String pay, long id1, int q1, long id2, int q2) {
        return "{\"name\":\"" + name + "\",\"fulfilment\":\"Pickup\",\"payment\":\"" + pay + "\",\"items\":[{\"productId\":" + id1 + ",\"qty\":" + q1 + "},{\"productId\":" + id2 + ",\"qty\":" + q2 + "}]}";
    }

    @Test @Order(1) void menuIsPublicAndPriced() throws Exception {
        jdbc.update("INSERT INTO products(name, category, unit_price) VALUES ('Chai', 'Drinks', 2.50), ('Pani Puri', 'Chaat', 7.99), ('Free sample', 'Other', 0)");
        chai = jdbc.queryForObject("SELECT id FROM products WHERE name='Chai'", Long.class); puri = jdbc.queryForObject("SELECT id FROM products WHERE name='Pani Puri'", Long.class);
        JsonNode m = mapper.readTree(mvc.perform(get("/api/shop/menu")).andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertEquals(2, m.get("items").size(), "zero-priced items are not for sale");
        mvc.perform(get("/api/online-sales")).andExpect(status().isUnauthorized());     // the sales side stays behind the owner login
    }

    @Test @Order(2) void checkoutPricesOnTheServerAndSavesTheOrder() throws Exception {
        // 2 x 2.50 + 1 x 7.99 = 12.99 ; tax 8.25% = 1.07 ; total 14.06
        JsonNode o = mapper.readTree(order("10.0.0.1", body("Asha", "online", chai, 2, puri, 1), 201));
        assertEquals("Paid", o.get("status").asText());
        assertEquals(0, new java.math.BigDecimal("12.99").compareTo(o.get("subtotal").decimalValue()));
        assertEquals(0, new java.math.BigDecimal("14.06").compareTo(o.get("total").decimalValue()));
        assertTrue(o.get("orderNo").asText().startsWith("W-"));
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM orders WHERE source='WEB' AND status='Paid'", Integer.class));
        assertEquals(2, jdbc.queryForObject("SELECT count(*) FROM order_items oi JOIN orders o ON o.id=oi.order_id WHERE o.source='WEB'", Integer.class));
        assertEquals("Online (demo)", jdbc.queryForObject("SELECT d.card_type FROM payment_details d JOIN payment_headers h ON h.id=d.payment_header_id JOIN orders o ON o.id=h.order_id WHERE o.source='WEB'", String.class));
        assertEquals("card", jdbc.queryForObject("SELECT d.method_group FROM payment_details d JOIN payment_headers h ON h.id=d.payment_header_id JOIN orders o ON o.id=h.order_id WHERE o.source='WEB'", String.class));
        assertEquals("Asha", jdbc.queryForObject("SELECT customer_name FROM web_orders", String.class));
    }

    @Test @Order(3) void badOrdersAreRefused() throws Exception {
        order("10.0.0.2", "{\"name\":\"\",\"items\":[{\"productId\":" + chai + ",\"qty\":1}]}", 400);           // no name
        order("10.0.0.2", "{\"name\":\"X\",\"items\":[]}", 400);                                                  // empty basket
        order("10.0.0.2", body("X", "online", chai, 0, puri, 1), 400);                                            // quantity 0
        order("10.0.0.2", body("X", "online", chai, 21, puri, 1), 400);                                           // too many
        order("10.0.0.2", body("X", "online", 999999, 1, puri, 1), 400);                                          // unknown product
        long free = jdbc.queryForObject("SELECT id FROM products WHERE name='Free sample'", Long.class);
        order("10.0.0.2", body("X", "online", free, 1, puri, 1), 400);                                            // not for sale
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM orders WHERE source='WEB'", Integer.class), "refused orders save nothing");
    }

    @Test @Order(4) void payAtPickupStaysOpenUntilTheOwnerSettlesIt() throws Exception {
        JsonNode o = mapper.readTree(order("10.0.0.3", body("Ravi", "pickup", chai, 1, puri, 1), 201));
        assertEquals("New", o.get("status").asText());
        JsonNode s = mapper.readTree(mvc.perform(get("/api/online-sales").header("Authorization", bearer())).andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertEquals(1, s.get("totals").get("orders").asInt(), "open orders are not revenue yet");
        assertEquals(1, s.get("open").get("orders").asInt());
        long id = jdbc.queryForObject("SELECT id FROM orders WHERE order_no = ?", Long.class, o.get("orderNo").asText());
        mvc.perform(post("/api/online-sales/" + id + "/paid")).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/online-sales/" + id + "/paid").header("Authorization", bearer())).andExpect(status().isOk());
        mvc.perform(post("/api/online-sales/" + id + "/paid").header("Authorization", bearer())).andExpect(status().isConflict());   // cannot be settled twice
        assertEquals("Cash", jdbc.queryForObject("SELECT d.method FROM payment_details d JOIN payment_headers h ON h.id=d.payment_header_id WHERE h.order_id=?", String.class, id));
        JsonNode s2 = mapper.readTree(mvc.perform(get("/api/online-sales").header("Authorization", bearer())).andReturn().getResponse().getContentAsString());
        assertEquals(2, s2.get("totals").get("orders").asInt());
        assertEquals(0, new java.math.BigDecimal("25.42").compareTo(s2.get("totals").get("revenue").decimalValue()));   // 14.06 + 11.36
    }

    @Test @Order(5) void webOrdersAppearInTheOrdersListAndTheDashboard() throws Exception {
        JsonNode list = mapper.readTree(mvc.perform(get("/api/orders?source=WEB").header("Authorization", bearer())).andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertEquals(2, list.get("total").asInt());
        JsonNode ds = mapper.readTree(mvc.perform(get("/api/dashboard").header("Authorization", bearer())).andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        double daily = 0; for (JsonNode d : ds.get("daily")) daily += d.get("gross").asDouble();
        assertEquals(25.42, daily, 0.001, "online sales are part of the dashboard's revenue");
        assertEquals(2, ds.get("sources").get("webOrders").asInt());
    }

    @Test @Order(6) void aSingleConnectionCannotFloodTheStore() throws Exception {
        for (int i = 0; i < 8; i++) order("10.9.9.9", body("Bot" + i, "online", chai, 1, puri, 1), 201);
        order("10.9.9.9", body("Bot9", "online", chai, 1, puri, 1), 429);
    }
}
