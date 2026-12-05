package com.chaatbar.dashboard.ingest;

import com.chaatbar.dashboard.AppProps;
import com.chaatbar.dashboard.analytics.AnalyticsService;
import com.chaatbar.dashboard.events.EventBus;
import com.chaatbar.dashboard.invoice.InvoiceService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import javax.sql.DataSource;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Upload pipeline: validate -> store the bytes -> process in the background -> record the outcome in upload_history.
 * One worker thread processes files in order, so two imports never write at the same time. Statuses:
 * UPLOADED, PROCESSING, COMPLETED, COMPLETED_WITH_WARNINGS, FAILED. A FAILED upload keeps its bytes so it can be retried.
 */
@Service
public class UploadService {
    private static final Logger log = LoggerFactory.getLogger(UploadService.class);
    private final DataSource dataSource; private final JdbcTemplate jdbc; private final ExcelImportService excel; private final CardTransactionService cards; private final DeviceInventoryService devices; private final InvoiceService invoices; private final AnalyticsService analytics; private final EventBus bus; private final AppProps props;
    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> { Thread t = new Thread(r, "upload-worker"); t.setDaemon(true); return t; });

    public UploadService(DataSource dataSource, JdbcTemplate jdbc, ExcelImportService excel, CardTransactionService cards, DeviceInventoryService devices, InvoiceService invoices, AnalyticsService analytics, EventBus bus, AppProps props) {
        this.dataSource = dataSource; this.jdbc = jdbc; this.excel = excel; this.cards = cards; this.devices = devices; this.invoices = invoices; this.analytics = analytics; this.bus = bus; this.props = props;
    }

    /** After a restart, anything that was queued or half-processed is processed again. */
    @EventListener(ApplicationReadyEvent.class)
    public void resume() {
        for (Long id : jdbc.query("SELECT h.id FROM upload_history h JOIN upload_files f ON f.upload_id = h.id WHERE h.status IN ('UPLOADED','PROCESSING') ORDER BY h.id", (rs, i) -> rs.getLong(1))) {
            jdbc.update("UPDATE upload_history SET status='UPLOADED' WHERE id = ?", id); enqueue(id);
        }
    }

    public Map<String, Object> submit(String originalName, byte[] bytes, String user) {
        String name = sanitize(originalName), ext = name.toLowerCase(Locale.ROOT);
        String type;
        if (ext.endsWith(".xlsx") || ext.endsWith(".xls")) type = "EXCEL"; else if (ext.endsWith(".pdf")) type = "PDF";
        else throw new ResponseStatusException(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "Only Excel (.xlsx, .xls) and PDF files are accepted.");
        if (bytes.length == 0) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "The file is empty.");
        if (bytes.length > props.uploadMaxMb() * 1024L * 1024L) throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE, "The file is larger than the " + props.uploadMaxMb() + " MB limit.");
        if (!magicOk(type, ext, bytes)) throw new ResponseStatusException(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "The file content does not match its extension.");
        long id = Objects.requireNonNull(jdbc.queryForObject("INSERT INTO upload_history(file_name, file_type, size_bytes, sha256, status, uploaded_by) VALUES (?,?,?,?,'UPLOADED',?) RETURNING id",
                Long.class, name, type, bytes.length, Hashing.sha256(bytes), user));
        jdbc.update("INSERT INTO upload_files(upload_id, content) VALUES (?,?)", id, bytes);
        publish(id); enqueue(id);
        return get(id);
    }

    public Map<String, Object> retry(long id) {
        int n = jdbc.update("UPDATE upload_history SET status='UPLOADED', message=NULL, records_imported=0, records_skipped=0, records_failed=0, finished_at=NULL WHERE id = ? AND status='FAILED' AND EXISTS (SELECT 1 FROM upload_files WHERE upload_id = ?)", id, id);
        if (n == 0) throw new ResponseStatusException(HttpStatus.CONFLICT, "Only a failed upload whose file is still stored can be retried.");
        publish(id); enqueue(id);
        return get(id);
    }

    private void enqueue(long id) { worker.submit(() -> process(id)); }

    private void process(long id) {
        try {
            Map<String, Object> row = jdbc.queryForMap("SELECT file_name, file_type FROM upload_history WHERE id = ?", id);
            List<byte[]> bytes = jdbc.query("SELECT content FROM upload_files WHERE upload_id = ?", (rs, i) -> rs.getBytes(1), id);
            if (bytes.isEmpty()) return;
            jdbc.update("UPDATE upload_history SET status='PROCESSING', started_at=now() WHERE id = ?", id); publish(id);
            Outcome o; boolean cardReport = false;
            try {
                String name = (String) row.get("file_name");
                if ("EXCEL".equals(row.get("file_type")) && cards.recognizes(bytes.get(0), name)) {
                    CardTransactionService.Result r = cards.importReport(bytes.get(0), name, id, msg -> progress(id, msg));
                    String msg = r.summary() + (r.errors().isEmpty() ? "" : " First problems: " + String.join(" | ", r.errors().stream().limit(5).toList()));
                    o = new Outcome(r.failed() > 0 ? "COMPLETED_WITH_WARNINGS" : "COMPLETED", r.imported(), r.skipped(), r.failed(), msg);
                    cardReport = true;
                } else if ("EXCEL".equals(row.get("file_type")) && devices.recognizes(bytes.get(0), name)) {
                    DeviceInventoryService.Result r = devices.importSheet(bytes.get(0), name, id);
                    String msg = r.summary() + (r.errors().isEmpty() ? "" : " First problems: " + String.join(" | ", r.errors().stream().limit(5).toList()));
                    o = new Outcome(r.failed() > 0 ? "COMPLETED_WITH_WARNINGS" : "COMPLETED", r.imported(), r.skipped(), r.failed(), msg);
                    cardReport = true;      // not sales data: the dashboard's figures do not change
                } else if ("EXCEL".equals(row.get("file_type"))) {
                    ExcelImportService.Result r = excel.importWorkbook(bytes.get(0), name, id, msg -> progress(id, msg));
                    String msg = r.summary() + (r.errors().isEmpty() ? "" : " First problems: " + String.join(" | ", r.errors().stream().limit(5).toList()));
                    o = new Outcome(r.failed() > 0 ? "COMPLETED_WITH_WARNINGS" : "COMPLETED", r.imported(), r.skipped(), r.failed(), msg);
                    cards.refreshLinks();   // new POS orders can change which card transactions match them
                } else o = invoices.ingest(id, name, bytes.get(0));
            } catch (IllegalArgumentException e) { o = Outcome.failed(e.getMessage()); }
            catch (Exception e) { log.error("Upload {} failed", id, e); o = Outcome.failed("Unexpected error while processing the file. Details are in the server log; the upload can be retried."); }
            jdbc.update("UPDATE upload_history SET status=?, records_imported=?, records_skipped=?, records_failed=?, message=?, finished_at=now() WHERE id = ?", o.status(), o.imported(), o.skipped(), o.failed(), o.message(), id);
            if (!o.status().equals("FAILED")) jdbc.update("DELETE FROM upload_files WHERE upload_id = ?", id);   // keep the bytes only while a retry is possible
            publish(id);
            if ("EXCEL".equals(row.get("file_type")) && !o.status().equals("FAILED") && !cardReport) analytics.changed("import");
        } catch (Exception e) { log.error("Upload worker error for {}", id, e); }
    }

    /** Progress text for a running import. Uses a separate autocommit connection: the import itself is one long transaction. */
    private void progress(long id, String message) {
        try (var c = dataSource.getConnection(); var ps = c.prepareStatement("UPDATE upload_history SET message = ? WHERE id = ? AND status = 'PROCESSING'")) {
            ps.setString(1, message); ps.setLong(2, id); ps.executeUpdate();
        } catch (Exception e) { log.debug("Could not record progress for upload {}", id, e); }
    }

    public Map<String, Object> get(long id) {
        List<Map<String, Object>> r = jdbc.queryForList(SELECT + " WHERE h.id = ?", id);
        if (r.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Upload not found");
        return r.get(0);
    }
    public List<Map<String, Object>> list() { return jdbc.queryForList(SELECT + " ORDER BY h.uploaded_at DESC, h.id DESC LIMIT 100"); }

    private static final String SELECT = """
            SELECT h.id, h.file_name AS "fileName", h.file_type AS "fileType", h.size_bytes AS "sizeBytes", h.status, h.records_imported AS "imported", h.records_skipped AS "skipped",
                   h.records_failed AS "failed", h.message, h.uploaded_by AS "uploadedBy", h.uploaded_at AS "uploadedAt", h.started_at AS "startedAt", h.finished_at AS "finishedAt",
                   (h.status = 'FAILED' AND EXISTS (SELECT 1 FROM upload_files f WHERE f.upload_id = h.id)) AS retryable
            FROM upload_history h""";

    private void publish(long id) { bus.publish("upload-updated", Map.of("id", id)); }

    static String sanitize(String n) {
        String s = n == null ? "upload" : n.replace('\\', '/'); s = s.substring(s.lastIndexOf('/') + 1).replaceAll("[\\p{Cntrl}]", "").trim();
        return s.isEmpty() ? "upload" : s.length() > 200 ? s.substring(s.length() - 200) : s;
    }
    private static boolean magicOk(String type, String ext, byte[] b) {
        if ("PDF".equals(type)) return b.length > 5 && new String(b, 0, 5, StandardCharsets.ISO_8859_1).equals("%PDF-");
        if (ext.endsWith(".xlsx")) return b.length > 4 && b[0] == 'P' && b[1] == 'K';
        return b.length > 8 && (b[0] & 0xFF) == 0xD0 && (b[1] & 0xFF) == 0xCF && (b[2] & 0xFF) == 0x11 && (b[3] & 0xFF) == 0xE0;
    }
}
