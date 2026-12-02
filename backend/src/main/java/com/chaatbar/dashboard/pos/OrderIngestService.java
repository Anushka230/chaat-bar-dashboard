package com.chaatbar.dashboard.pos;

import com.chaatbar.dashboard.AppProps;
import com.chaatbar.dashboard.ingest.Hashing;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.*;

/**
 * Writes live POS orders (source = POS) into the same tables the Excel import fills.
 * Idempotent on (source, external_id): an identical re-delivery is counted as a duplicate and changes nothing,
 * a changed re-delivery replaces that one order's lines and payments.
 */
@Service
public class OrderIngestService {
    public record Result(int accepted, int duplicates, int failed, List<String> errors, LocalDateTime newestOrder) {}

    private final JdbcTemplate jdbc; private final TransactionTemplate tx; private final ObjectMapper mapper; private final ZoneId zone;

    public OrderIngestService(JdbcTemplate jdbc, TransactionTemplate tx, ObjectMapper mapper, AppProps props) {
        this.jdbc = jdbc; this.tx = tx; this.mapper = mapper; this.zone = ZoneId.of(props.timezone());
    }

    public Result ingest(List<PosOrder> orders) {
        return tx.execute(st -> {
            int ok = 0, dup = 0, bad = 0; List<String> errors = new ArrayList<>(); LocalDateTime newest = null;
            Map<String, Long> products = new HashMap<>();
            for (PosOrder o : orders) {
                String problem = o == null ? "empty order" : o.problem(zone);
                if (problem != null) { bad++; if (errors.size() < 20) errors.add((o == null ? "?" : o.externalId()) + ": " + problem); continue; }
                LocalDateTime ts = o.parseTime(zone);
                if (newest == null || ts.isAfter(newest)) newest = ts;
                String hash; try { hash = Hashing.md5(mapper.writeValueAsString(o)); } catch (Exception e) { throw new IllegalStateException(e); }
                List<Long> ids = jdbc.query("""
                        INSERT INTO orders(source, external_id, order_no, order_ts, business_date, hour_of_day, channel, order_type_raw, status, discount, row_hash)
                        VALUES ('POS',?,?,?,?,?,?,?,?,?,?)
                        ON CONFLICT (source, external_id) DO UPDATE SET order_ts=EXCLUDED.order_ts, business_date=EXCLUDED.business_date, hour_of_day=EXCLUDED.hour_of_day, channel=EXCLUDED.channel,
                          order_type_raw=EXCLUDED.order_type_raw, status=EXCLUDED.status, discount=EXCLUDED.discount, row_hash=EXCLUDED.row_hash, updated_at=now()
                        WHERE orders.row_hash IS DISTINCT FROM EXCLUDED.row_hash
                        RETURNING id""", (rs, i) -> rs.getLong(1),
                        o.externalId(), o.externalId(), ts, ts.toLocalDate(), ts.getHour(), o.normChannel(), o.channel(), o.normStatus(), o.discountOrZero(), hash);
                if (ids.isEmpty()) { dup++; continue; }       // identical order already stored
                long orderId = ids.get(0);
                jdbc.update("DELETE FROM order_items WHERE order_id = ?", orderId);        // a changed order is rewritten as a whole
                jdbc.update("DELETE FROM payment_headers WHERE order_id = ?", orderId);
                if (o.lines() != null) for (PosOrder.Line l : o.lines()) {
                    long pid = products.computeIfAbsent(l.name() == null ? "" : l.name().trim().toLowerCase(Locale.ROOT), k -> productId(l));
                    jdbc.update("INSERT INTO order_items(order_id, product_id, qty, unit_price, status) VALUES (?,?,?,?,?)", orderId, pid, l.qty() == null || l.qty().signum() == 0 ? BigDecimal.ONE : l.qty(), l.unitPrice(), l.voided() ? "Void" : "New");
                }
                Long headerId = jdbc.queryForObject("INSERT INTO payment_headers(order_id, bill_amount, tax_amount, total_amount) VALUES (?,?,?,?) RETURNING id", Long.class, orderId, o.bill(), o.taxOrZero(), o.totalCharged());
                boolean first = true;
                if (o.payments() != null) for (PosOrder.Pay p : o.payments()) {
                    jdbc.update("INSERT INTO payment_details(payment_header_id, method, method_group, amount, tip_amount) VALUES (?,?,?,?,?)", headerId, p.method() == null || p.method().isBlank() ? "Unknown" : p.method(), PosOrder.methodGroup(p.method()), p.amount(), first ? o.tipOrZero() : BigDecimal.ZERO);
                    first = false;
                }
                ok++;
            }
            return new Result(ok, dup, bad, errors, newest);
        });
    }

    /** Find a product by name (case-insensitive), preferring one that came from the POS item list; create it if it is new. */
    private long productId(PosOrder.Line l) {
        String name = l.name() == null || l.name().isBlank() ? "Unnamed item" : l.name().trim();
        List<Long> ids = jdbc.query("SELECT id FROM products WHERE lower(name) = lower(?) ORDER BY gid NULLS LAST LIMIT 1", (rs, i) -> rs.getLong(1), name);
        if (!ids.isEmpty()) return ids.get(0);
        String cat = l.category() == null || l.category().isBlank() ? "Other" : l.category().trim();
        return Objects.requireNonNull(jdbc.queryForObject("INSERT INTO products(name, category, unit_price) VALUES (?,?,?) RETURNING id", Long.class, name, cat, l.unitPrice()));
    }
}
