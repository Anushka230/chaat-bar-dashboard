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

/** The "Merchant System Details" workbook: devices are stored once, tidied, and shown without touching any sales figure. */
@SpringBootTest
@AutoConfigureMockMvc
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class DeviceInventoryTest {
    static final String BASE = System.getenv().getOrDefault("TEST_DB_URL", "jdbc:postgresql://localhost:5434/chaatbar_test"),
            USER = System.getenv().getOrDefault("TEST_DB_USER", "chaatbar"), PASSWORD = System.getenv().getOrDefault("TEST_DB_PASSWORD", "");
    static final String DB_URL;
    static {   // its own database, so this class cannot disturb (or be disturbed by) the other integration tests
        DB_URL = BASE.substring(0, BASE.lastIndexOf('/') + 1) + "chaatbar_test_devices";
        try (var c = java.sql.DriverManager.getConnection(BASE, USER, PASSWORD); var st = c.createStatement()) { st.execute("DROP DATABASE IF EXISTS chaatbar_test_devices WITH (FORCE)"); st.execute("CREATE DATABASE chaatbar_test_devices"); }
        catch (Exception e) { throw new IllegalStateException(e); }
    }
    static final String EMAIL = "owner@devices.test", PW = "correct-horse-battery";

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", () -> DB_URL); r.add("spring.datasource.username", () -> USER); r.add("spring.datasource.password", () -> PASSWORD);
        r.add("app.jwt-secret", () -> "devices-test-jwt-secret-that-is-long-enough-012345");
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
        JsonNode r = mapper.readTree(mvc.perform(multipart("/api/uploads").file(new MockMultipartFile("file", "devices.xlsx", "application/octet-stream", bytes)).header("Authorization", bearer())).andExpect(status().isAccepted()).andReturn().getResponse().getContentAsString());
        for (int i = 0; i < 300; i++) { JsonNode u = json("/api/uploads/" + r.get("id").asLong()); String s = u.get("status").asText(); if (!s.equals("UPLOADED") && !s.equals("PROCESSING")) return u; Thread.sleep(100); }
        fail("upload did not finish"); return null;
    }

    static byte[] sheet(Object[][] rows) throws Exception {
        try (XSSFWorkbook wb = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            Sheet sh = wb.createSheet("Sheet1"); Row h = sh.createRow(0);
            String[] cols = {"Sr#", "Category", "Device Type", "Device Description /Details (Merchant System)", "Hardware Type"};
            for (int i = 0; i < cols.length; i++) h.createCell(i).setCellValue(cols[i]);
            for (int r = 0; r < rows.length; r++) { Row row = sh.createRow(r + 1); for (int c = 0; c < rows[r].length; c++) { Object v = rows[r][c]; if (v instanceof Number n) row.createCell(c).setCellValue(n.doubleValue()); else if (v != null) row.createCell(c).setCellValue(v.toString()); } }
            wb.write(out); return out.toByteArray();
        }
    }

    @Test @Order(1) void importsOnceTidiesValuesAndSkipsDuplicates() throws Exception {
        Object[][] rows = {
                {1, "Device", "Smart system (Monitor inbuilt pos)  ", "DESKTOP-TEST1", "External Device"},
                {2, "Device", " Keyboard ", "Usb keyboard", "External Device"},
                {null, "Printer", "Multi Use Printer", "PDF Writer", "Internal Device"},     // no Sr#
                {4, "Printer", "Receipt Printer ", "EPSON TM-T20II", "External Device"},
                {5, "Device", "Keyboard", "usb  KEYBOARD", "External Device"},                // same device, different spacing/case
        };
        JsonNode u = upload(sheet(rows));
        assertEquals("COMPLETED", u.get("status").asText(), u.toString());
        assertEquals(4, u.get("imported").asInt()); assertEquals(1, u.get("skipped").asInt());
        assertEquals(4, jdbc.queryForObject("SELECT count(*) FROM merchant_devices", Integer.class));
        assertEquals("Smart system (Monitor inbuilt pos)", jdbc.queryForObject("SELECT device_type_clean FROM merchant_devices WHERE sr_no = 1", String.class));
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM merchant_devices WHERE sr_no IS NULL", Integer.class));
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM merchant_devices WHERE NOT is_external", Integer.class));
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM orders", Integer.class), "a device list creates no sales");
    }

    @Test @Order(2) void uploadingTheSameFileAgainAddsNothing() throws Exception {
        JsonNode u = upload(sheet(new Object[][]{{1, "Device", "Smart system (Monitor inbuilt pos)  ", "DESKTOP-TEST1", "External Device"}}));
        assertEquals(0, u.get("imported").asInt()); assertEquals(1, u.get("skipped").asInt());
        assertEquals(4, jdbc.queryForObject("SELECT count(*) FROM merchant_devices", Integer.class));
    }

    @Test @Order(3) void apiListsDevicesWithSummary() throws Exception {
        JsonNode d = json("/api/devices");
        assertEquals(4, d.get("items").size()); assertEquals(4, d.get("summary").get("total").asInt());
        assertEquals(3, d.get("summary").get("external").asInt()); assertEquals(1, d.get("summary").get("internal").asInt()); assertEquals(2, d.get("summary").get("categories").asInt());
        mvc.perform(get("/api/devices")).andExpect(status().isUnauthorized());
    }

    @Test @Order(4) void aWorkbookWithoutTheDeviceColumnsIsNotMistakenForOne() throws Exception {
        try (XSSFWorkbook wb = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            wb.createSheet("Sheet1").createRow(0).createCell(0).setCellValue("Something else");
            wb.write(out);
            JsonNode u = upload(out.toByteArray());
            assertNotEquals("COMPLETED", u.get("status").asText());     // goes down the POS path and is rejected there
        }
        assertEquals(4, jdbc.queryForObject("SELECT count(*) FROM merchant_devices", Integer.class));
    }
}
