package com.chaatbar.dashboard.analytics;

import com.chaatbar.dashboard.events.EventBus;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.time.LocalDate;
import java.util.*;

/** Read-only endpoints behind the owner login: dashboard dataset, live-update stream, and the paginated order list. */
@RestController
@RequestMapping("/api")
public class DashboardController {
    private static final Set<String> STATUS = Set.of("Paid", "Cancelled", "New"), CHANNEL = Set.of("Counter", "Dine-in", "Carry-out"), GROUP = Set.of("card", "cash", "other"), SOURCE = Set.of("EXCEL", "POS", "WEB");
    private final AnalyticsService analytics; private final EventBus bus; private final JdbcTemplate jdbc;

    public DashboardController(AnalyticsService analytics, EventBus bus, JdbcTemplate jdbc) { this.analytics = analytics; this.bus = bus; this.jdbc = jdbc; }

    @GetMapping(value = "/dashboard", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<byte[]> dashboard() { return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(analytics.datasetJson()); }

    /** Server-Sent Events: "data-changed" whenever an import, upload or POS delivery changes the numbers. */
    @GetMapping(value = "/events", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter events() { return bus.subscribe(); }

    @GetMapping("/orders")
    public Map<String, Object> orders(@RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "25") int size,
                                      @RequestParam(required = false) String q, @RequestParam(required = false) String from, @RequestParam(required = false) String to,
                                      @RequestParam(required = false) String status, @RequestParam(required = false) String channel,
                                      @RequestParam(required = false) String payment, @RequestParam(required = false) String source) {
        size = Math.min(Math.max(size, 1), 100); page = Math.max(page, 0);
        StringBuilder where = new StringBuilder(" WHERE 1=1"); List<Object> args = new ArrayList<>();
        if (q != null && !q.isBlank()) { where.append(" AND o.order_no ILIKE ?"); args.add("%" + q.trim().replace("%", "") + "%"); }
        if (from != null && !from.isBlank()) { where.append(" AND o.business_date >= ?"); args.add(date(from)); }
        if (to != null && !to.isBlank()) { where.append(" AND o.business_date <= ?"); args.add(date(to)); }
        if (status != null && !status.isBlank()) { require(STATUS, status, "status"); where.append(" AND o.status = ?"); args.add(status); }
        if (channel != null && !channel.isBlank()) { require(CHANNEL, channel, "channel"); where.append(" AND o.channel = ?"); args.add(channel); }
        if (source != null && !source.isBlank()) { require(SOURCE, source, "source"); where.append(" AND o.source = ?"); args.add(source); }
        if (payment != null && !payment.isBlank()) {
            require(GROUP, payment, "payment");
            where.append(" AND EXISTS (SELECT 1 FROM payment_headers ph JOIN payment_details pd ON pd.payment_header_id = ph.id WHERE ph.order_id = o.id AND pd.method_group = ?)"); args.add(payment);
        }
        Long total = jdbc.queryForObject("SELECT count(*) FROM orders o" + where, Long.class, args.toArray());
        List<Object> pageArgs = new ArrayList<>(args); pageArgs.add(size); pageArgs.add(page * size);
        List<Map<String, Object>> rows = jdbc.queryForList("""
                SELECT o.id, o.order_no AS "orderNo", to_char(o.order_ts, 'YYYY-MM-DD"T"HH24:MI:SS') AS "orderTs", o.channel, o.status, o.source, o.discount,
                       coalesce(pay.total, 0) AS total, coalesce(pay.tax, 0) AS tax,
                       (SELECT string_agg(DISTINCT pd.method_group, ',' ORDER BY pd.method_group) FROM payment_headers ph JOIN payment_details pd ON pd.payment_header_id = ph.id WHERE ph.order_id = o.id) AS methods,
                       (SELECT count(*) FROM order_items oi WHERE oi.order_id = o.id AND oi.status <> 'Void') AS items
                FROM orders o LEFT JOIN (SELECT order_id, sum(total_amount) total, sum(tax_amount) tax FROM payment_headers GROUP BY order_id) pay ON pay.order_id = o.id
                """ + where + " ORDER BY o.order_ts DESC, o.id DESC LIMIT ? OFFSET ?", pageArgs.toArray());
        return Map.of("items", rows, "total", total == null ? 0 : total, "page", page, "size", size);
    }

    @GetMapping("/orders/{id}")
    public Map<String, Object> order(@PathVariable long id) {
        List<Map<String, Object>> head = jdbc.queryForList("""
                SELECT o.id, o.order_no AS "orderNo", to_char(o.order_ts, 'YYYY-MM-DD"T"HH24:MI:SS') AS "orderTs", o.channel, o.status, o.source, o.discount, o.tax_percent AS "taxPercent", o.void_reason AS "voidReason"
                FROM orders o WHERE o.id = ?""", id);
        if (head.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Order not found");
        Map<String, Object> m = new LinkedHashMap<>(head.get(0));
        m.put("items", jdbc.queryForList("SELECT p.name, p.category, oi.qty, oi.unit_price AS \"unitPrice\", oi.qty * oi.unit_price AS amount, oi.status FROM order_items oi JOIN products p ON p.id = oi.product_id WHERE oi.order_id = ? ORDER BY oi.id", id));
        m.put("payments", jdbc.queryForList("""
                SELECT pd.method, pd.method_group AS "group", pd.card_type AS "cardType", pd.amount, pd.change_amount AS "change", pd.tip_amount AS tip
                FROM payment_headers ph JOIN payment_details pd ON pd.payment_header_id = ph.id WHERE ph.order_id = ? ORDER BY pd.id""", id));
        m.put("totals", jdbc.queryForMap("SELECT coalesce(sum(bill_amount),0) AS bill, coalesce(sum(tax_amount),0) AS tax, coalesce(sum(total_amount),0) AS total FROM payment_headers WHERE order_id = ?", id));
        return m;
    }

    private static LocalDate date(String s) { try { return LocalDate.parse(s); } catch (Exception e) { throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Dates must be yyyy-MM-dd"); } }
    private static void require(Set<String> allowed, String v, String name) { if (!allowed.contains(v)) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid " + name); }
}
