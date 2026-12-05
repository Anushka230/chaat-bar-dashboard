package com.chaatbar.dashboard.shop;

import com.chaatbar.dashboard.AppProps;
import com.chaatbar.dashboard.analytics.AnalyticsService;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.security.MessageDigest;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.*;

/**
 * The online store. Customers pick items on the public page; the server prices the basket from the products table
 * (the browser's prices are never trusted), then writes an ordinary order (source = WEB) with its lines and payment,
 * so the dashboard's charts and the Orders page pick it up with no special cases.
 * Tips are saved on the payment (payment_details.tip_amount) and never added to the bill, so revenue stays tax-inclusive sales only.
 * No card data is ever collected: "online" payment is a demo card checkout recorded as CreditCard / "Online (demo)".
 */
@Service
public class WebOrderService {
    public static final BigDecimal TAX_PERCENT = new BigDecimal("8.25");
    static final int MAX_LINES = 25, MAX_QTY = 20;

    public record Item(long productId, int qty) {}
    /** tipMode: none | 5 | 10 | 15 | custom (percent tips are of the pre-tax subtotal; custom uses tipAmount). */
    public record Request(String name, String fulfilment, String payment, String note, List<Item> items, String tipMode, BigDecimal tipAmount) {}
    static final BigDecimal MAX_TIP = new BigDecimal("500.00");

    private final JdbcTemplate jdbc; private final TransactionTemplate tx; private final AnalyticsService analytics; private final ZoneId zone;

    public WebOrderService(JdbcTemplate jdbc, TransactionTemplate tx, AnalyticsService analytics, AppProps props) {
        this.jdbc = jdbc; this.tx = tx; this.analytics = analytics; this.zone = ZoneId.of(props.timezone());
    }

    /** The best-selling priced items, which is what a first-time visitor expects to see. */
    public List<Map<String, Object>> menu() {
        return jdbc.queryForList("""
                SELECT p.id, p.name, p.category, p.unit_price AS price
                FROM products p
                LEFT JOIN (SELECT oi.product_id, sum(oi.qty) AS sold FROM order_items oi JOIN orders o ON o.id = oi.order_id
                           WHERE o.status = 'Paid' AND oi.status <> 'Void' GROUP BY oi.product_id) s ON s.product_id = p.id
                WHERE NOT p.disabled AND p.unit_price > 0 AND p.unit_price < 100
                ORDER BY coalesce(s.sold, 0) DESC, p.name LIMIT 48""");
    }

    public Map<String, Object> place(Request r) {
        if (r == null) throw bad("Empty order.");
        String name = clean(r.name(), 40);
        if (name.isEmpty()) throw bad("Please enter your name.");
        String fulfilment = "Dine-in".equalsIgnoreCase(r.fulfilment()) ? "Dine-in" : "Pickup";
        String payment = "pickup".equalsIgnoreCase(r.payment()) ? "pickup" : "online";
        String note = clean(r.note(), 200);
        if (r.items() == null || r.items().isEmpty()) throw bad("Your basket is empty.");
        Map<Long, Integer> basket = new LinkedHashMap<>();
        for (Item i : r.items()) {
            if (i == null || i.qty() < 1 || i.qty() > MAX_QTY) throw bad("Quantity must be between 1 and " + MAX_QTY + ".");
            basket.merge(i.productId(), i.qty(), Integer::sum);
        }
        if (basket.size() > MAX_LINES) throw bad("Too many different items in one order.");
        for (int q : basket.values()) if (q > MAX_QTY) throw bad("Quantity must be between 1 and " + MAX_QTY + ".");

        String marks = String.join(",", Collections.nCopies(basket.size(), "?"));
        Map<Long, Object[]> products = new HashMap<>();
        jdbc.query("SELECT id, name, unit_price FROM products WHERE NOT disabled AND unit_price > 0 AND id IN (" + marks + ")",
                rs -> { products.put(rs.getLong(1), new Object[]{rs.getString(2), rs.getBigDecimal(3)}); }, basket.keySet().toArray());
        for (Long id : basket.keySet()) if (!products.containsKey(id)) throw bad("An item in your basket is no longer available. Please refresh the menu.");

        BigDecimal subtotal = BigDecimal.ZERO;
        for (var e : basket.entrySet()) subtotal = subtotal.add(((BigDecimal) products.get(e.getKey())[1]).multiply(BigDecimal.valueOf(e.getValue())));
        BigDecimal tax = subtotal.multiply(TAX_PERCENT).divide(BigDecimal.valueOf(100), 2, RoundingMode.HALF_UP);
        BigDecimal total = subtotal.add(tax);
        String tipChoice = tipChoice(r.tipMode());
        BigDecimal tip = tip(tipChoice, r.tipAmount(), subtotal);
        BigDecimal payable = total.add(tip);
        boolean paidNow = payment.equals("online");
        LocalDateTime ts = LocalDateTime.now(zone);
        final BigDecimal fSub = subtotal;

        Map<String, Object> out = tx.execute(st -> {
            long seq = Objects.requireNonNull(jdbc.queryForObject("SELECT nextval('web_order_seq')", Long.class));
            String orderNo = "W-" + ts.format(DateTimeFormatter.BASIC_ISO_DATE) + "-" + seq;
            String external = "WEB-" + UUID.randomUUID();
            long orderId = Objects.requireNonNull(jdbc.queryForObject("""
                    INSERT INTO orders(source, external_id, order_no, order_ts, business_date, hour_of_day, channel, order_type_raw, status, discount, tax_percent, row_hash)
                    VALUES ('WEB',?,?,?,?,?,?,?,?,0,?,?) RETURNING id""", Long.class,
                    external, orderNo, ts, ts.toLocalDate(), ts.getHour(), fulfilment.equals("Dine-in") ? "Dine-in" : "Carry-out", "Online " + fulfilment, paidNow ? "Paid" : "New", TAX_PERCENT, md5(external)));
            for (var e : basket.entrySet())
                jdbc.update("INSERT INTO order_items(order_id, product_id, qty, unit_price, status) VALUES (?,?,?,?, 'New')", orderId, e.getKey(), e.getValue(), products.get(e.getKey())[1]);
            long header = Objects.requireNonNull(jdbc.queryForObject("INSERT INTO payment_headers(order_id, bill_amount, tax_amount, total_amount) VALUES (?,?,?,?) RETURNING id", Long.class, orderId, fSub, tax, total));
            if (paidNow) jdbc.update("INSERT INTO payment_details(payment_header_id, method, method_group, card_type, amount, tip_amount) VALUES (?, 'CreditCard', 'card', 'Online (demo)', ?, ?)", header, total, tip);
            jdbc.update("INSERT INTO web_orders(order_id, customer_name, fulfilment, payment_choice, note, subtotal, tax, total, tip, tip_choice) VALUES (?,?,?,?,?,?,?,?,?,?)",
                    orderId, name, fulfilment, payment, note.isEmpty() ? null : note, fSub, tax, total, tip, tipChoice);
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("orderNo", orderNo); m.put("status", paidNow ? "Paid" : "New"); m.put("fulfilment", fulfilment); m.put("payment", payment);
            m.put("subtotal", fSub); m.put("tax", tax); m.put("total", total); m.put("name", name);
            m.put("tip", tip); m.put("tipChoice", tipChoice); m.put("payable", payable);
            return m;
        });
        analytics.changed("web");
        return out;
    }

    /** Owner action: a pay-at-pickup order becomes Paid (cash) or is cancelled. */
    public void settle(long orderId, boolean paid) {
        Boolean ok = tx.execute(st -> {
            List<Map<String, Object>> rows = jdbc.queryForList("SELECT o.status, w.total FROM orders o JOIN web_orders w ON w.order_id = o.id WHERE o.id = ? AND o.source = 'WEB'", orderId);
            if (rows.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Online order not found.");
            if (!"New".equals(rows.get(0).get("status"))) throw new ResponseStatusException(HttpStatus.CONFLICT, "Only open orders can be settled.");
            jdbc.update("UPDATE orders SET status = ?, updated_at = now() WHERE id = ?", paid ? "Paid" : "Cancelled", orderId);
            if (paid) jdbc.update("INSERT INTO payment_details(payment_header_id, method, method_group, amount, tip_amount) SELECT ph.id, 'Cash', 'cash', ph.total_amount, w.tip FROM payment_headers ph JOIN web_orders w ON w.order_id = ph.order_id WHERE ph.order_id = ?", orderId);
            return true;
        });
        if (Boolean.TRUE.equals(ok)) analytics.changed("web");
    }

    /** Sales of the online store, for the owner's dashboard. */
    public Map<String, Object> sales(String from, String to) {
        StringBuilder w = new StringBuilder(" WHERE 1=1"); List<Object> a = new ArrayList<>();
        if (from != null && !from.isBlank()) { w.append(" AND o.business_date >= ?::date"); a.add(from); }
        if (to != null && !to.isBlank()) { w.append(" AND o.business_date <= ?::date"); a.add(to); }
        String base = " FROM web_orders w JOIN orders o ON o.id = w.order_id" + w;
        String paid = base + " AND o.status = 'Paid'";
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("totals", jdbc.queryForMap("SELECT count(*) AS orders, coalesce(sum(w.total),0) AS revenue, coalesce(sum(w.tax),0) AS tax, coalesce(sum(w.tip),0) AS tips, coalesce(round(avg(w.total),2),0) AS \"avgOrder\", count(DISTINCT w.customer_name) AS customers" + paid, a.toArray()));
        out.put("open", jdbc.queryForMap("SELECT count(*) AS orders, coalesce(sum(w.total),0) AS amount" + base + " AND o.status = 'New'", a.toArray()));
        out.put("byDay", jdbc.queryForList("SELECT to_char(o.business_date,'YYYY-MM-DD') AS day, count(*) AS orders, sum(w.total) AS revenue" + paid + " GROUP BY o.business_date ORDER BY o.business_date", a.toArray()));
        out.put("byPayment", jdbc.queryForList("SELECT CASE w.payment_choice WHEN 'online' THEN 'Paid online (demo)' ELSE 'Pay at pickup' END AS method, count(*) AS orders, sum(w.total) AS revenue" + paid + " GROUP BY w.payment_choice ORDER BY 3 DESC", a.toArray()));
        out.put("byFulfilment", jdbc.queryForList("SELECT w.fulfilment, count(*) AS orders, sum(w.total) AS revenue" + paid + " GROUP BY w.fulfilment ORDER BY 3 DESC", a.toArray()));
        List<Object> a2 = new ArrayList<>(a);
        out.put("topItems", jdbc.queryForList("SELECT p.name, sum(oi.qty) AS qty, sum(oi.qty * oi.unit_price) AS revenue FROM order_items oi JOIN products p ON p.id = oi.product_id JOIN orders o ON o.id = oi.order_id JOIN web_orders w ON w.order_id = o.id" + w + " AND o.status = 'Paid' GROUP BY p.name ORDER BY 3 DESC LIMIT 8", a2.toArray()));
        out.put("recent", jdbc.queryForList("""
                SELECT o.id, o.order_no AS "orderNo", to_char(o.order_ts,'YYYY-MM-DD"T"HH24:MI:SS') AS "orderTs", o.status, w.customer_name AS customer, w.fulfilment, w.payment_choice AS payment, w.total, w.tip, w.note,
                       (SELECT string_agg(oi.qty::int || ' x ' || p.name, ', ' ORDER BY p.name) FROM order_items oi JOIN products p ON p.id = oi.product_id WHERE oi.order_id = o.id) AS items""" + base + " ORDER BY o.order_ts DESC, o.id DESC LIMIT 25", a.toArray()));
        return out;
    }

    /** The tip option the customer picked; anything unrecognised is refused rather than guessed. */
    static String tipChoice(String mode) {
        if (mode == null || mode.isBlank() || mode.equalsIgnoreCase("none")) return "none";
        String m = mode.trim().toLowerCase(Locale.ROOT);
        if (m.equals("5") || m.equals("10") || m.equals("15") || m.equals("custom")) return m;
        throw bad("Choose a tip: no tip, 5%, 10%, 15% or a custom amount.");
    }
    /** Percent tips are worked out on the pre-tax subtotal; a custom tip must be a non-negative amount with at most 2 decimals. */
    static BigDecimal tip(String choice, BigDecimal custom, BigDecimal subtotal) {
        switch (choice) {
            case "none": return BigDecimal.ZERO.setScale(2);
            case "custom":
                if (custom == null) throw bad("Enter your tip amount.");
                if (custom.signum() < 0) throw bad("A tip cannot be negative.");
                if (custom.stripTrailingZeros().scale() > 2) throw bad("A tip can have at most 2 decimal places.");
                if (custom.compareTo(MAX_TIP) > 0) throw bad("A tip cannot be more than $500.");
                return custom.setScale(2, RoundingMode.UNNECESSARY);
            default: return subtotal.multiply(new BigDecimal(choice)).divide(BigDecimal.valueOf(100), 2, RoundingMode.HALF_UP);
        }
    }

    private static String clean(String s, int max) {
        if (s == null) return "";
        String t = s.replaceAll("\\p{Cntrl}", " ").trim().replaceAll("\\s+", " ");
        return t.length() > max ? t.substring(0, max) : t;
    }
    private static ResponseStatusException bad(String m) { return new ResponseStatusException(HttpStatus.BAD_REQUEST, m); }
    private static String md5(String s) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("MD5").digest(s.getBytes(java.nio.charset.StandardCharsets.UTF_8))); }
        catch (Exception e) { throw new IllegalStateException(e); }
    }
}
