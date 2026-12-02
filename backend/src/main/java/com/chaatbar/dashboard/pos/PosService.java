package com.chaatbar.dashboard.pos;

import com.chaatbar.dashboard.analytics.AnalyticsService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.*;

/** Receives POS deliveries, records every one in pos_sync_logs, and keeps the integration status current. */
@Service
public class PosService {
    private static final Logger log = LoggerFactory.getLogger(PosService.class);
    public static final int MAX_BATCH = 1000;
    public enum Kind { WEBHOOK, POLL, FILE, MANUAL, RETRY }
    public record Outcome(long logId, String status, int received, int accepted, int duplicates, int failed, List<String> errors) {}

    private final JdbcTemplate jdbc; private final ObjectMapper mapper; private final OrderIngestService ingest; private final AnalyticsService analytics;

    public PosService(JdbcTemplate jdbc, ObjectMapper mapper, OrderIngestService ingest, AnalyticsService analytics) { this.jdbc = jdbc; this.mapper = mapper; this.ingest = ingest; this.analytics = analytics; }

    /** Parse a JSON body (one order or an array), ingest it, and log the result. Never throws: failures are recorded for retry. */
    public Outcome receive(String body, Kind kind) {
        List<PosOrder> orders;
        try {
            JsonNode node = mapper.readTree(body);
            orders = node.isArray() ? Arrays.asList(mapper.treeToValue(node, PosOrder[].class)) : List.of(mapper.treeToValue(node, PosOrder.class));
            if (orders.size() > MAX_BATCH) return record(kind, "FAILED", orders.size(), 0, 0, orders.size(), "Batch too large: send at most " + MAX_BATCH + " orders per request", body, List.of());
        } catch (Exception e) {
            return record(kind, "FAILED", 0, 0, 0, 1, "Body is not valid order JSON", body, List.of());
        }
        try {
            OrderIngestService.Result r = ingest.ingest(orders);
            String status = r.failed() == 0 ? "SUCCESS" : r.accepted() + r.duplicates() > 0 ? "PARTIAL" : "FAILED";
            Outcome o = record(kind, status, orders.size(), r.accepted(), r.duplicates(), r.failed(), r.errors().isEmpty() ? null : String.join("; ", r.errors()), r.failed() > 0 ? body : null, r.errors());
            if (r.accepted() > 0) {
                jdbc.update("UPDATE pos_integrations SET last_event_at = GREATEST(coalesce(last_event_at, ?), ?) WHERE code='primary'", r.newestOrder(), r.newestOrder());
                analytics.changed("pos");
            }
            return o;
        } catch (Exception e) {
            log.error("POS ingestion failed", e);
            return record(kind, "FAILED", orders.size(), 0, 0, orders.size(), "Database error while saving the orders; the delivery can be retried", body, List.of());
        }
    }

    private Outcome record(Kind kind, String status, int received, int accepted, int dup, int failed, String error, String payload, List<String> errors) {
        long id = Objects.requireNonNull(jdbc.queryForObject("""
                INSERT INTO pos_sync_logs(integration_id, kind, status, orders_received, accepted, duplicates, failed, error, payload)
                VALUES ((SELECT id FROM pos_integrations WHERE code='primary'),?,?,?,?,?,?,?,?) RETURNING id""", Long.class, kind.name(), status, received, accepted, dup, failed, error, payload));
        if (status.equals("FAILED")) jdbc.update("UPDATE pos_integrations SET failed_count = failed_count + 1, status = 'ERROR', last_error = ? WHERE code='primary'", error);
        else jdbc.update("UPDATE pos_integrations SET last_success_at = now(), status = 'CONNECTED', last_error = NULL, enabled = TRUE WHERE code='primary'");
        return new Outcome(id, status, received, accepted, dup, failed, errors);
    }

    /** Re-run a failed or partial delivery from its stored payload. */
    public Optional<Outcome> retry(long logId) {
        List<String> payload = jdbc.query("SELECT payload FROM pos_sync_logs WHERE id = ? AND payload IS NOT NULL", (rs, i) -> rs.getString(1), logId);
        if (payload.isEmpty()) return Optional.empty();
        Outcome o = receive(payload.get(0), Kind.RETRY);
        jdbc.update("UPDATE pos_sync_logs SET retried_at = now() WHERE id = ?", logId);
        if (!o.status().equals("FAILED")) jdbc.update("UPDATE pos_sync_logs SET payload = NULL WHERE id = ? AND ? <> 'PARTIAL'", logId, o.status());
        return Optional.of(o);
    }

    public Map<String, Object> status(boolean webhookConfigured) {
        Map<String, Object> m = new LinkedHashMap<>(jdbc.queryForMap("""
                SELECT code, name, mode, enabled, status, last_success_at, to_char(last_event_at, 'YYYY-MM-DD"T"HH24:MI:SS') AS last_event_at, last_error, failed_count FROM pos_integrations WHERE code='primary'"""));
        m.put("webhookConfigured", webhookConfigured);
        m.put("syncedOrders", jdbc.queryForObject("SELECT count(*) FROM orders WHERE source='POS'", Long.class));
        m.put("historicalOrders", jdbc.queryForObject("SELECT count(*) FROM orders WHERE source='EXCEL'", Long.class));
        m.put("recentFailures", jdbc.queryForObject("SELECT count(*) FROM pos_sync_logs WHERE status <> 'SUCCESS' AND retried_at IS NULL", Long.class));
        return m;
    }

    public List<Map<String, Object>> logs(int limit) {
        return jdbc.queryForList("SELECT id, received_at, kind, status, orders_received, accepted, duplicates, failed, error, (payload IS NOT NULL AND retried_at IS NULL) AS retryable, retried_at FROM pos_sync_logs ORDER BY received_at DESC LIMIT ?", Math.min(Math.max(limit, 1), 200));
    }
}
