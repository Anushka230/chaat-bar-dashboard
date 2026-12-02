package com.chaatbar.dashboard.invoice;

import com.chaatbar.dashboard.events.EventBus;
import com.chaatbar.dashboard.ingest.Hashing;
import com.chaatbar.dashboard.ingest.Outcome;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.*;

/** Reads invoice PDFs into vendors / invoices / invoice_items, keeps the original file, and supports owner review. */
@Service
public class InvoiceService {
    public record Edit(String vendor, String invoiceNumber, LocalDate invoiceDate, LocalDate dueDate, BigDecimal subtotal, BigDecimal tax, BigDecimal total, String paymentStatus, boolean confirm) {}

    private final JdbcTemplate jdbc; private final TransactionTemplate tx; private final OcrService ocr; private final EventBus bus;
    public InvoiceService(JdbcTemplate jdbc, TransactionTemplate tx, OcrService ocr, EventBus bus) { this.jdbc = jdbc; this.tx = tx; this.ocr = ocr; this.bus = bus; }

    public Outcome ingest(long uploadId, String filename, byte[] pdf) {
        String sha = Hashing.sha256(pdf);
        List<Map<String, Object>> existing = jdbc.queryForList("SELECT id, status FROM invoices WHERE file_sha256 = ?", sha);
        if (!existing.isEmpty()) {
            if ("FAILED".equals(existing.get(0).get("status"))) jdbc.update("DELETE FROM invoices WHERE id = ?", existing.get(0).get("id"));   // a retry replaces the failed attempt
            else return new Outcome("COMPLETED_WITH_WARNINGS", 0, 1, 0, "Duplicate: this exact file is already on file as invoice #" + existing.get(0).get("id") + ".");
        }

        String text = ""; String method = "TEXT";
        try (PDDocument doc = Loader.loadPDF(pdf)) { text = new PDFTextStripper().getText(doc); }
        catch (Exception e) { return Outcome.failed("The file could not be read as a PDF: " + e.getMessage()); }
        if (text.isBlank()) {
            Optional<String> o = ocr.extract(pdf);
            if (o.isPresent()) { text = o.get(); method = "OCR"; }
            else {
                String why = ocr.available() ? "OCR found no readable text in this scan." : "This PDF is a scan (no text layer) and OCR is not available on the server.";
                storeFailed(uploadId, filename, pdf, sha, why);
                return Outcome.failed(why + " The original file was kept.");
            }
        }
        InvoiceParser.Extraction x = InvoiceParser.parse(text);
        final String m = method;
        try {
            return tx.execute(st -> save(uploadId, filename, pdf, sha, x, m));
        } catch (DuplicateKeyException e) {
            return new Outcome("COMPLETED_WITH_WARNINGS", 0, 1, 0, "Duplicate: invoice " + x.number() + " from " + x.vendor() + " is already on file.");
        }
    }

    private Outcome save(long uploadId, String filename, byte[] pdf, String sha, InvoiceParser.Extraction x, String method) {
        Long vendorId = x.vendor() == null ? null : vendorId(x.vendor());
        if (vendorId != null && x.number() != null) {
            List<Long> dup = jdbc.query("SELECT id FROM invoices WHERE vendor_id = ? AND lower(invoice_number) = lower(?)", (rs, i) -> rs.getLong(1), vendorId, x.number());
            if (!dup.isEmpty()) return new Outcome("COMPLETED_WITH_WARNINGS", 0, 1, 0, "Duplicate: invoice " + x.number() + " from " + x.vendor() + " is already on file (#" + dup.get(0) + ").");
        }
        String status = x.warnings().isEmpty() ? "EXTRACTED" : "NEEDS_REVIEW";
        long id = Objects.requireNonNull(jdbc.queryForObject("""
                INSERT INTO invoices(vendor_id, invoice_number, invoice_date, due_date, subtotal, tax, total, payment_status, status, confidence, extraction_method, warnings, file_name, file_sha256, upload_id)
                VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?) RETURNING id""", Long.class,
                vendorId, x.number(), x.invoiceDate(), x.dueDate(), x.subtotal(), x.tax(), x.total(), x.paymentStatus(), status, x.confidence(), method, x.warnings().isEmpty() ? null : String.join("; ", x.warnings()), filename, sha, uploadId));
        int n = 1;
        for (InvoiceParser.Line l : x.lines()) jdbc.update("INSERT INTO invoice_items(invoice_id, line_no, description, qty, unit_price, amount) VALUES (?,?,?,?,?,?)", id, n++, l.description(), l.qty(), l.unitPrice(), l.amount());
        jdbc.update("INSERT INTO invoice_files(invoice_id, content, size_bytes) VALUES (?,?,?)", id, pdf, pdf.length);
        bus.publish("invoices-changed", Map.of("id", id));
        return x.warnings().isEmpty()
                ? new Outcome("COMPLETED", 1, 0, 0, "Invoice read (" + method + "): " + x.vendor() + " " + x.number() + ", total " + x.total())
                : new Outcome("COMPLETED_WITH_WARNINGS", 1, 0, 0, "Invoice saved for review: " + String.join("; ", x.warnings()));
    }

    private void storeFailed(long uploadId, String filename, byte[] pdf, String sha, String why) {
        tx.executeWithoutResult(st -> {
            long id = Objects.requireNonNull(jdbc.queryForObject("INSERT INTO invoices(status, warnings, file_name, file_sha256, upload_id) VALUES ('FAILED',?,?,?,?) RETURNING id", Long.class, why, filename, sha, uploadId));
            jdbc.update("INSERT INTO invoice_files(invoice_id, content, size_bytes) VALUES (?,?,?)", id, pdf, pdf.length);
        });
        bus.publish("invoices-changed", Map.of());
    }

    private long vendorId(String name) {
        String clean = name.trim().replaceAll("\\s+", " "), key = clean.toLowerCase(Locale.ROOT);
        return Objects.requireNonNull(jdbc.queryForObject("""
                INSERT INTO vendors(name, name_key) VALUES (?,?) ON CONFLICT (name_key) DO UPDATE SET name_key = EXCLUDED.name_key RETURNING id""", Long.class, clean, key));
    }

    /** Owner review: correct the extracted fields and optionally confirm the invoice. */
    public void edit(long id, Edit e) {
        tx.executeWithoutResult(st -> {
            Long vendorId = e.vendor() == null || e.vendor().isBlank() ? null : vendorId(e.vendor());
            String number = e.invoiceNumber() == null || e.invoiceNumber().isBlank() ? null : e.invoiceNumber().trim();
            String ps = e.paymentStatus() == null ? "UNKNOWN" : e.paymentStatus();
            int n = jdbc.update("""
                    UPDATE invoices SET vendor_id=?, invoice_number=?, invoice_date=?, due_date=?, subtotal=?, tax=?, total=?, payment_status=?,
                      status = CASE WHEN ? THEN 'CONFIRMED' WHEN status='FAILED' THEN 'NEEDS_REVIEW' ELSE status END, reviewed_at = CASE WHEN ? THEN now() ELSE reviewed_at END
                    WHERE id = ?""", vendorId, number, e.invoiceDate(), e.dueDate(), e.subtotal(), e.tax(), e.total(), ps, e.confirm(), e.confirm(), id);
            if (n == 0) throw new NoSuchElementException();
        });
        bus.publish("invoices-changed", Map.of("id", id));
    }

    public boolean delete(long id) {
        boolean ok = jdbc.update("DELETE FROM invoices WHERE id = ?", id) > 0;
        if (ok) bus.publish("invoices-changed", Map.of("id", id));
        return ok;
    }
}
