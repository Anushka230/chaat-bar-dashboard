package com.chaatbar.dashboard;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

@RestController
@RequestMapping("/api")
public class DashboardController {
    private final DatasetService svc;
    private final ObjectMapper mapper;
    private final String adminKey, posKey;

    public DashboardController(DatasetService svc, ObjectMapper mapper, @Value("${app.admin-key}") String adminKey, @Value("${app.pos-api-key}") String posKey) {
        this.svc = svc; this.mapper = mapper; this.adminKey = adminKey; this.posKey = posKey;
    }

    /** The full pre-aggregated dataset; the Angular app filters it client-side by date range. */
    @GetMapping(value = "/dataset", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<byte[]> dataset() {
        if (!svc.ready()) throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Dataset is still loading");
        // no-cache: uploads and POS pushes must show up on the next refresh
        return ResponseEntity.ok().cacheControl(CacheControl.noCache()).body(svc.json());
    }

    @GetMapping("/status")
    public Map<String, Object> status() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("ready", svc.ready()); m.put("loadedAt", String.valueOf(svc.loadedAt())); m.put("summary", svc.summary());
        m.put("posOrders", svc.pushedCount()); m.put("documents", svc.docCount());
        m.put("uploadsEnabled", !adminKey.isBlank()); m.put("webhookEnabled", !posKey.isBlank());
        return m;
    }

    /** Upload a POS workbook (.xlsx) or an invoice/receipt (.pdf). Requires X-Admin-Key; disabled unless ADMIN_KEY is set. */
    @PostMapping(value = "/uploads", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public Map<String, Object> upload(@RequestHeader(value = "X-Admin-Key", required = false) String key, @RequestParam("file") MultipartFile file) throws Exception {
        requireKey(adminKey, key, "Uploads are disabled (ADMIN_KEY is not set on the server)");
        String name = file.getOriginalFilename() == null ? "upload" : file.getOriginalFilename();
        String ext = name.toLowerCase(Locale.ROOT);
        byte[] bytes = file.getBytes();
        try {
            if (ext.endsWith(".xlsx")) return Map.of("kind", "workbook", "name", name, "message", svc.replaceWorkbook(bytes, name));
            if (ext.endsWith(".pdf")) {
                if (bytes.length < 5 || !new String(bytes, 0, 5, StandardCharsets.ISO_8859_1).equals("%PDF-")) throw new IllegalArgumentException("This file is not a valid PDF.");
                return Map.of("kind", "pdf", "name", name, "document", svc.addDocument(bytes, name));
            }
            throw new IllegalArgumentException("Only .xlsx workbooks and .pdf invoices/receipts are supported.");
        } catch (IllegalArgumentException e) {
            svc.recordRejected(ext.endsWith(".pdf") ? "pdf" : "workbook", name, e.getMessage());
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, e.getMessage());
        } catch (java.io.IOException e) {
            svc.recordRejected(ext.endsWith(".pdf") ? "pdf" : "workbook", name, "File could not be read: " + e.getMessage());
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "File could not be read; is it corrupted?");
        }
    }

    @DeleteMapping("/documents/{id}")
    public Map<String, Object> deleteDocument(@RequestHeader(value = "X-Admin-Key", required = false) String key, @PathVariable String id) throws Exception {
        requireKey(adminKey, key, "Uploads are disabled (ADMIN_KEY is not set on the server)");
        if (!svc.deleteDocument(id)) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "No such document");
        return Map.of("deleted", id);
    }

    /**
     * POS webhook. A POS (or middleware such as Zapier/Make) POSTs one order object or an array of them, authenticated with
     * X-Api-Key = POS_API_KEY. Ingestion is idempotent on externalId, so retries are safe.
     */
    @PostMapping(value = "/pos/orders", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<Map<String, Object>> posOrders(@RequestHeader(value = "X-Api-Key", required = false) String key, @RequestBody String body) throws Exception {
        requireKey(posKey, key, "POS webhook is disabled (POS_API_KEY is not set on the server)");
        List<PosOrder> orders;
        try {
            var node = mapper.readTree(body);
            orders = node.isArray() ? List.of(mapper.treeToValue(node, PosOrder[].class)) : List.of(mapper.treeToValue(node, PosOrder.class));
        } catch (Exception e) { throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Body must be an order object or an array of orders"); }
        if (orders.size() > 1000) throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE, "Send at most 1000 orders per request");
        var r = svc.ingestOrders(orders, "pos-webhook", "webhook");
        Map<String, Object> out = Map.of("accepted", r.accepted(), "rejected", r.rejected(), "errors", r.errors());
        return ResponseEntity.status(r.accepted() == 0 && r.rejected() > 0 ? HttpStatus.UNPROCESSABLE_ENTITY : HttpStatus.OK).body(out);
    }

    private static void requireKey(String expected, String given, String disabledMsg) {
        if (expected.isBlank()) throw new ResponseStatusException(HttpStatus.FORBIDDEN, disabledMsg);
        if (given == null || !MessageDigest.isEqual(given.getBytes(StandardCharsets.UTF_8), expected.getBytes(StandardCharsets.UTF_8)))
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Invalid key");
    }
}
