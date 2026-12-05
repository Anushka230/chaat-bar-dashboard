package com.chaatbar.dashboard.analytics;

import com.chaatbar.dashboard.events.EventBus;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.*;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Builds the dashboard dataset from the database with SQL aggregates. Nothing is cached across data changes:
 * every import or POS delivery calls {@link #changed}, which drops the cache and notifies open dashboards over SSE.
 *
 * Rules (unchanged from the original workbook analysis): revenue = payment records of orders in status Paid
 * (total = bill + tax, net = bill); New (never settled) and Cancelled orders are counted separately.
 */
@Service
public class AnalyticsService {
    private final JdbcTemplate jdbc; private final ObjectMapper mapper; private final EventBus bus;
    private volatile byte[] cache;
    private final AtomicLong version = new AtomicLong(1);
    private static final String[] CHANNELS = {"Counter", "Dine-in", "Carry-out"};

    public AnalyticsService(JdbcTemplate jdbc, ObjectMapper mapper, EventBus bus) { this.jdbc = jdbc; this.mapper = mapper; this.bus = bus; }

    public long version() { return version.get(); }

    public void changed(String reason) {
        cache = null;
        bus.publish("data-changed", Map.of("version", version.incrementAndGet(), "reason", reason));
    }

    public synchronized byte[] datasetJson() {
        if (cache == null) { try { cache = mapper.writeValueAsBytes(build()); } catch (Exception e) { throw new IllegalStateException("Could not build dashboard data", e); } }
        return cache;
    }

    private static double r2(double v) { return Math.round(v * 100.0) / 100.0; }

    private static final String PAY_CTES = """
            WITH pay AS (SELECT order_id, sum(bill_amount) bill, sum(tax_amount) tax, sum(total_amount) total FROM payment_headers GROUP BY order_id),
            tender AS (SELECT ph.order_id,
                sum(CASE WHEN pd.method_group='card' THEN pd.amount - pd.change_amount ELSE 0 END) card,
                sum(CASE WHEN pd.method_group='cash' THEN pd.amount - pd.change_amount ELSE 0 END) cash,
                sum(CASE WHEN pd.method_group='other' THEN pd.amount - pd.change_amount ELSE 0 END) oth,
                sum(pd.tip_amount) tip
              FROM payment_details pd JOIN payment_headers ph ON ph.id = pd.payment_header_id GROUP BY ph.order_id)
            """;

    private Map<String, Object> build() {
        Long orders = jdbc.queryForObject("SELECT count(*) FROM orders", Long.class);
        Map<String, Object> out = new LinkedHashMap<>();
        if (orders == null || orders == 0) {
            out.put("empty", true); out.put("meta", Map.of("business", "The Chaat Bar", "source", "Restaurant database")); return out;
        }

        // ---- daily
        Map<String, Object> daily = new LinkedHashMap<>();
        jdbc.query(PAY_CTES + """
                SELECT o.business_date d,
                  count(*) FILTER (WHERE o.status='Paid') n,
                  coalesce(sum(pay.bill)   FILTER (WHERE o.status='Paid'),0) net,
                  coalesce(sum(pay.tax)    FILTER (WHERE o.status='Paid'),0) tax,
                  coalesce(sum(pay.total)  FILTER (WHERE o.status='Paid'),0) gross,
                  coalesce(sum(o.discount) FILTER (WHERE o.status='Paid'),0) disc,
                  coalesce(sum(tender.tip) FILTER (WHERE o.status='Paid'),0) tip,
                  coalesce(sum(tender.cash) FILTER (WHERE o.status='Paid'),0) cash,
                  coalesce(sum(tender.card) FILTER (WHERE o.status='Paid'),0) card,
                  coalesce(sum(tender.oth)  FILTER (WHERE o.status='Paid'),0) oth,
                  count(*) FILTER (WHERE o.status='Paid' AND o.channel='Counter') c_n,   coalesce(sum(pay.total) FILTER (WHERE o.status='Paid' AND o.channel='Counter'),0) c_r,
                  count(*) FILTER (WHERE o.status='Paid' AND o.channel='Dine-in') d_n,   coalesce(sum(pay.total) FILTER (WHERE o.status='Paid' AND o.channel='Dine-in'),0) d_r,
                  count(*) FILTER (WHERE o.status='Paid' AND o.channel='Carry-out') k_n, coalesce(sum(pay.total) FILTER (WHERE o.status='Paid' AND o.channel='Carry-out'),0) k_r,
                  count(*) FILTER (WHERE o.status='Cancelled') cx, count(*) FILTER (WHERE o.status='New') opn
                FROM orders o LEFT JOIN pay ON pay.order_id = o.id LEFT JOIN tender ON tender.order_id = o.id
                GROUP BY o.business_date ORDER BY o.business_date""", rs -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("n", rs.getInt("n")); m.put("net", r2(rs.getDouble("net"))); m.put("tax", r2(rs.getDouble("tax"))); m.put("gross", r2(rs.getDouble("gross")));
            m.put("disc", r2(rs.getDouble("disc"))); m.put("tip", r2(rs.getDouble("tip"))); m.put("cash", r2(rs.getDouble("cash"))); m.put("card", r2(rs.getDouble("card"))); m.put("oth", r2(rs.getDouble("oth")));
            Map<String, Object> t = new LinkedHashMap<>();
            t.put(CHANNELS[0], List.of(rs.getInt("c_n"), r2(rs.getDouble("c_r")))); t.put(CHANNELS[1], List.of(rs.getInt("d_n"), r2(rs.getDouble("d_r")))); t.put(CHANNELS[2], List.of(rs.getInt("k_n"), r2(rs.getDouble("k_r"))));
            m.put("t", t); m.put("cx", rs.getInt("cx")); m.put("open", rs.getInt("opn"));
            daily.put(rs.getDate("d").toString(), m);
        });

        // ---- hourly
        List<Object> hourly = new ArrayList<>();
        jdbc.query(PAY_CTES + """
                SELECT o.business_date d, o.hour_of_day h, count(*) n, coalesce(sum(pay.total),0) g
                FROM orders o LEFT JOIN pay ON pay.order_id = o.id WHERE o.status='Paid' GROUP BY 1,2 ORDER BY 1,2""",
                rs -> { hourly.add(List.of(rs.getDate("d").toString(), rs.getInt("h"), rs.getInt("n"), r2(rs.getDouble("g")))); });

        // ---- item sales (product index = position in `items`)
        TreeMap<Long, Integer> idx = new TreeMap<>(); List<Object[]> sales = new ArrayList<>();
        jdbc.query("""
                SELECT o.business_date d, oi.product_id p, sum(oi.qty) q, sum(oi.qty * oi.unit_price) r
                FROM order_items oi JOIN orders o ON o.id = oi.order_id WHERE o.status='Paid' AND oi.status <> 'Void' GROUP BY 1,2 ORDER BY 1,2""",
                rs -> { sales.add(new Object[]{rs.getDate("d").toString(), rs.getLong("p"), rs.getDouble("q"), rs.getDouble("r")}); idx.put(rs.getLong("p"), 0); });
        List<Object> items = new ArrayList<>(); Map<Long, String> names = new HashMap<>();
        jdbc.query("SELECT id, name, category FROM products ORDER BY id", rs -> {
            long id = rs.getLong(1); names.put(id, rs.getString(2));
            if (idx.containsKey(id)) { idx.put(id, items.size()); items.add(List.of(rs.getString(2), rs.getString(3))); }
        });
        List<Object> isales = new ArrayList<>();
        for (Object[] s : sales) isales.add(List.of(s[0], idx.get((Long) s[1]), Math.rint((Double) s[2]) == (Double) s[2] ? (Object) ((Double) s[2]).longValue() : r2((Double) s[2]), r2((Double) s[3])));

        // ---- frequently bought together (orders with 2..12 distinct items)
        List<Object> pairs = new ArrayList<>();
        jdbc.query("""
                WITH li AS (SELECT DISTINCT oi.order_id, oi.product_id FROM order_items oi JOIN orders o ON o.id = oi.order_id WHERE o.status='Paid' AND oi.status <> 'Void'),
                     cnt AS (SELECT order_id, count(*) c FROM li GROUP BY order_id)
                SELECT a.product_id x, b.product_id y, count(*) n FROM li a JOIN li b ON a.order_id = b.order_id AND a.product_id < b.product_id JOIN cnt ON cnt.order_id = a.order_id
                WHERE cnt.c <= 12 GROUP BY 1,2 ORDER BY n DESC, x, y LIMIT 12""",
                rs -> { pairs.add(List.of(names.get(rs.getLong("x")), names.get(rs.getLong("y")), rs.getInt("n"))); });

        // ---- basket size
        Map<String, Object> basket = new LinkedHashMap<>(); Map<String, Object> dist = new LinkedHashMap<>();
        jdbc.query("SELECT least(floor(s), 8)::int k, count(*) n FROM (SELECT oi.order_id, sum(oi.qty) s FROM order_items oi JOIN orders o ON o.id = oi.order_id WHERE o.status='Paid' AND oi.status <> 'Void' GROUP BY oi.order_id) x GROUP BY 1 ORDER BY 1",
                rs -> { dist.put(String.valueOf(rs.getInt("k")), rs.getInt("n")); });
        Double avg = jdbc.queryForObject("SELECT coalesce(avg(s),0) FROM (SELECT sum(oi.qty) s FROM order_items oi JOIN orders o ON o.id = oi.order_id WHERE o.status='Paid' AND oi.status <> 'Void' GROUP BY oi.order_id) x", Double.class);
        basket.put("avg_items", r2(avg == null ? 0 : avg)); basket.put("dist", dist);

        // ---- voids and cancellations
        Map<String, Object> reasons = new LinkedHashMap<>();
        jdbc.query("SELECT coalesce(nullif(void_reason,''),'Unspecified') r, count(*) n FROM orders WHERE status='Cancelled' GROUP BY 1 ORDER BY 2 DESC, 1", rs -> { reasons.put(rs.getString("r"), rs.getInt("n")); });
        Map<String, Object> voids = new LinkedHashMap<>();
        voids.put("cancelled", jdbc.queryForObject("SELECT count(*) FROM orders WHERE status='Cancelled'", Integer.class)); voids.put("reasons", reasons);
        Map<String, Object> vl = jdbc.queryForMap("SELECT count(*) n, coalesce(sum(qty*unit_price),0) v FROM order_items WHERE status='Void'");
        voids.put("void_lines", ((Number) vl.get("n")).intValue()); voids.put("void_line_value", r2(((Number) vl.get("v")).doubleValue()));

        // ---- menu list and meta
        List<Object> menu = new ArrayList<>();
        jdbc.query("SELECT name, category, unit_price, hot_item, disabled FROM products WHERE unit_price IS NOT NULL ORDER BY category_code NULLS LAST, id", rs -> {
            Map<String, Object> m = new LinkedHashMap<>(); m.put("name", rs.getString(1)); m.put("cat", rs.getString(2)); m.put("price", r2(rs.getDouble(3))); m.put("hot", rs.getBoolean(4)); m.put("off", rs.getBoolean(5)); menu.add(m);
        });
        Map<String, Object> taxRates = new LinkedHashMap<>();
        jdbc.query("SELECT tax_percent::float8 t, count(*) n FROM orders WHERE tax_percent IS NOT NULL GROUP BY 1 ORDER BY 2 DESC", rs -> { taxRates.put(trimZero(rs.getDouble("t")), rs.getInt("n")); });
        Map<String, Object> rows = new LinkedHashMap<>();
        for (String t : List.of("orders", "order_items", "payment_headers", "payment_details", "products")) rows.put(t, jdbc.queryForObject("SELECT count(*) FROM " + t, Long.class));
        Map<String, Object> meta = new LinkedHashMap<>();
        meta.put("business", "The Chaat Bar"); meta.put("source", "Restaurant database");
        meta.put("first", daily.keySet().iterator().next()); meta.put("last", new ArrayList<>(daily.keySet()).get(daily.size() - 1));
        meta.put("tax_rates", taxRates); meta.put("rows", rows);
        Map<String, Object> sources = new LinkedHashMap<>();
        sources.put("workbookOrders", jdbc.queryForObject("SELECT count(*) FROM orders WHERE source='EXCEL'", Long.class));
        sources.put("posOrders", jdbc.queryForObject("SELECT count(*) FROM orders WHERE source='POS'", Long.class));
        sources.put("webOrders", jdbc.queryForObject("SELECT count(*) FROM orders WHERE source='WEB'", Long.class));
        sources.put("documents", jdbc.queryForObject("SELECT count(*) FROM invoices", Long.class));

        out.put("meta", meta); out.put("daily", daily); out.put("hourly", hourly); out.put("items", items); out.put("isales", isales);
        out.put("pairs", pairs); out.put("basket", basket); out.put("voids", voids); out.put("menu", menu); out.put("sources", sources); out.put("version", version.get());
        return out;
    }

    private static String trimZero(double d) { return d == Math.rint(d) ? String.valueOf((long) d) : String.valueOf(d); }
}
