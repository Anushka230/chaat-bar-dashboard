package com.chaatbar.dashboard.invoice;

import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.*;

@RestController
@RequestMapping("/api/invoices")
public class InvoiceController {
    public record EditRequest(@Size(max = 200) String vendor, @Size(max = 80) String invoiceNumber, LocalDate invoiceDate, LocalDate dueDate,
                              @DecimalMin("0") BigDecimal subtotal, @DecimalMin("0") BigDecimal tax, @DecimalMin("0") BigDecimal total,
                              @Pattern(regexp = "PAID|UNPAID|UNKNOWN") String paymentStatus, boolean confirm) {}

    private final JdbcTemplate jdbc; private final InvoiceService service;
    public InvoiceController(JdbcTemplate jdbc, InvoiceService service) { this.jdbc = jdbc; this.service = service; }

    private static final String SELECT = """
            SELECT i.id, v.name AS vendor, i.invoice_number AS "invoiceNumber", i.invoice_date AS "invoiceDate", i.due_date AS "dueDate", i.subtotal, i.tax, i.total, i.currency,
                   i.payment_status AS "paymentStatus", i.status, i.confidence, i.extraction_method AS "method", i.warnings, i.file_name AS "fileName", i.uploaded_at AS "uploadedAt", i.reviewed_at AS "reviewedAt"
            FROM invoices i LEFT JOIN vendors v ON v.id = i.vendor_id""";

    @GetMapping
    public List<Map<String, Object>> list(@RequestParam(required = false) String status, @RequestParam(required = false) String q) {
        StringBuilder w = new StringBuilder(" WHERE 1=1"); List<Object> a = new ArrayList<>();
        if (status != null && !status.isBlank()) { w.append(" AND i.status = ?"); a.add(status); }
        if (q != null && !q.isBlank()) { w.append(" AND (v.name ILIKE ? OR i.invoice_number ILIKE ? OR i.file_name ILIKE ?)"); String p = "%" + q.trim().replace("%", "") + "%"; a.add(p); a.add(p); a.add(p); }
        return jdbc.queryForList(SELECT + w + " ORDER BY coalesce(i.invoice_date, i.uploaded_at::date) DESC, i.id DESC LIMIT 500", a.toArray());
    }

    /** Spending summaries use every invoice that was read successfully (FAILED ones have no figures). */
    @GetMapping("/summary")
    public Map<String, Object> summary() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("monthly", jdbc.queryForList("""
                SELECT to_char(coalesce(invoice_date, uploaded_at::date), 'YYYY-MM') AS month, coalesce(sum(total),0) AS total, coalesce(sum(tax),0) AS tax, count(*) AS count
                FROM invoices WHERE status <> 'FAILED' AND total IS NOT NULL GROUP BY 1 ORDER BY 1"""));
        m.put("vendors", jdbc.queryForList("""
                SELECT coalesce(v.name, 'Unknown vendor') AS vendor, coalesce(sum(i.total),0) AS total, count(*) AS count
                FROM invoices i LEFT JOIN vendors v ON v.id = i.vendor_id WHERE i.status <> 'FAILED' AND i.total IS NOT NULL GROUP BY 1 ORDER BY 2 DESC LIMIT 12"""));
        m.put("totals", jdbc.queryForMap("""
                SELECT count(*) FILTER (WHERE status <> 'FAILED') AS invoices, coalesce(sum(total) FILTER (WHERE status <> 'FAILED'),0) AS spend, coalesce(sum(tax) FILTER (WHERE status <> 'FAILED'),0) AS tax,
                       coalesce(sum(total) FILTER (WHERE payment_status = 'UNPAID' AND status <> 'FAILED'),0) AS unpaid,
                       count(*) FILTER (WHERE status IN ('NEEDS_REVIEW','FAILED')) AS "needAttention" FROM invoices"""));
        return m;
    }

    @GetMapping("/{id}")
    public Map<String, Object> one(@PathVariable long id) {
        List<Map<String, Object>> r = jdbc.queryForList(SELECT + " WHERE i.id = ?", id);
        if (r.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Invoice not found");
        Map<String, Object> m = new LinkedHashMap<>(r.get(0));
        m.put("lines", jdbc.queryForList("SELECT line_no AS \"lineNo\", description, qty, unit_price AS \"unitPrice\", amount FROM invoice_items WHERE invoice_id = ? ORDER BY line_no", id));
        return m;
    }

    @PutMapping("/{id}")
    public Map<String, Object> edit(@PathVariable long id, @Valid @RequestBody EditRequest b) {
        if (b.confirm() && (b.total() == null || b.vendor() == null || b.vendor().isBlank())) throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "A vendor and a total are required to confirm an invoice");
        try { service.edit(id, new InvoiceService.Edit(b.vendor(), b.invoiceNumber(), b.invoiceDate(), b.dueDate(), b.subtotal(), b.tax(), b.total(), b.paymentStatus(), b.confirm())); }
        catch (NoSuchElementException e) { throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Invoice not found"); }
        catch (DuplicateKeyException e) { throw new ResponseStatusException(HttpStatus.CONFLICT, "Another invoice from this vendor already has that invoice number"); }
        return one(id);
    }

    /** The original uploaded PDF, exactly as received. */
    @GetMapping("/{id}/file")
    public ResponseEntity<byte[]> file(@PathVariable long id) {
        List<Object[]> r = jdbc.query("SELECT f.content, i.file_name FROM invoice_files f JOIN invoices i ON i.id = f.invoice_id WHERE f.invoice_id = ?", (rs, n) -> new Object[]{rs.getBytes(1), rs.getString(2)}, id);
        if (r.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "File not found");
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_PDF)
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment().filename((String) r.get(0)[1], StandardCharsets.UTF_8).build().toString())
                .header("X-Content-Type-Options", "nosniff").body((byte[]) r.get(0)[0]);
    }

    @DeleteMapping("/{id}")
    public Map<String, Object> delete(@PathVariable long id) {
        if (!service.delete(id)) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Invoice not found");
        return Map.of("deleted", id);
    }
}
