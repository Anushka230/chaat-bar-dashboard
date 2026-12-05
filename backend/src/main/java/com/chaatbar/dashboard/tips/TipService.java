package com.chaatbar.dashboard.tips;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDate;
import java.util.*;

/**
 * Tip analytics. Tips are read from payment_details.tip_amount, the field the Excel import, the POS feed and the online store already fill,
 * so there is no second copy to drift out of step. Only paid orders count, and a tip is never part of sales: sales are the payment headers'
 * total_amount (bill + tax), exactly as the rest of the dashboard computes revenue.
 */
@Service
public class TipService {
    private final JdbcTemplate jdbc;
    public TipService(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    private static LocalDate date(String s, String name) {
        if (s == null || s.isBlank()) return null;
        try { return LocalDate.parse(s.trim()); } catch (Exception e) { throw new ResponseStatusException(HttpStatus.BAD_REQUEST, name + " must be a date like 2026-12-31."); }
    }

    public Map<String, Object> report(String fromS, String toS) {
        LocalDate from = date(fromS, "from"), to = date(toS, "to");
        if (from != null && to != null && from.isAfter(to)) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "The start date is after the end date.");
        StringBuilder w = new StringBuilder(); List<Object> a = new ArrayList<>();
        if (from != null) { w.append(" AND o.business_date >= ?"); a.add(java.sql.Date.valueOf(from)); }
        if (to != null) { w.append(" AND o.business_date <= ?"); a.add(java.sql.Date.valueOf(to)); }

        String ord = """
                WITH ord AS (
                  SELECT o.id, o.business_date AS d, coalesce(p.bill, 0) AS bill, coalesce(p.total, 0) AS total, coalesce(t.tip, 0) AS tip
                  FROM orders o
                  LEFT JOIN (SELECT order_id, sum(bill_amount) AS bill, sum(total_amount) AS total FROM payment_headers GROUP BY order_id) p ON p.order_id = o.id
                  LEFT JOIN (SELECT ph.order_id, sum(pd.tip_amount) AS tip FROM payment_details pd JOIN payment_headers ph ON ph.id = pd.payment_header_id GROUP BY ph.order_id) t ON t.order_id = o.id
                  WHERE o.status = 'Paid'""" + w + ")\n";

        Map<String, Object> out = new LinkedHashMap<>();
        Map<String, Object> t = jdbc.queryForMap(ord + """
                SELECT count(*) AS orders, count(*) FILTER (WHERE tip > 0) AS tipped, coalesce(sum(tip), 0) AS tips, coalesce(sum(total), 0) AS sales, coalesce(sum(bill), 0) AS net,
                       coalesce(round(avg(tip), 2), 0) AS "avgPerOrder", coalesce(round(avg(tip) FILTER (WHERE tip > 0), 2), 0) AS "avgWhenTipped", coalesce(max(tip), 0) AS largest
                FROM ord""", a.toArray());
        double tips = ((Number) t.get("tips")).doubleValue(), sales = ((Number) t.get("sales")).doubleValue(), net = ((Number) t.get("net")).doubleValue();
        long orders = ((Number) t.get("orders")).longValue(), tipped = ((Number) t.get("tipped")).longValue();
        Map<String, Object> totals = new LinkedHashMap<>(t);
        totals.put("tipRateOfNet", net > 0 ? Math.round(tips / net * 10000.0) / 10000.0 : 0);      // tips as a share of the pre-tax bill
        totals.put("tippedShare", orders > 0 ? Math.round((double) tipped / orders * 10000.0) / 10000.0 : 0);
        out.put("totals", totals);
        out.put("note", "Tips are shown separately and are not included in sales. Sales = bill + tax of paid orders.");
        out.put("byDay", jdbc.queryForList(ord + "SELECT to_char(d, 'YYYY-MM-DD') AS day, count(*) AS orders, count(*) FILTER (WHERE tip > 0) AS tipped, coalesce(sum(tip), 0) AS tips, coalesce(sum(total), 0) AS sales FROM ord GROUP BY d ORDER BY d", a.toArray()));
        out.put("byMonth", jdbc.queryForList(ord + "SELECT to_char(d, 'YYYY-MM') AS month, count(*) AS orders, count(*) FILTER (WHERE tip > 0) AS tipped, coalesce(sum(tip), 0) AS tips, coalesce(sum(total), 0) AS sales FROM ord GROUP BY 1 ORDER BY 1", a.toArray()));
        out.put("byRate", jdbc.queryForList(ord + """
                SELECT bucket, count(*) AS orders FROM (SELECT CASE WHEN tip <= 0 THEN '0 No tip' WHEN bill <= 0 THEN '1 Under 10%' WHEN tip / bill < 0.10 THEN '1 Under 10%'
                       WHEN tip / bill < 0.15 THEN '2 10% to 14.9%' WHEN tip / bill < 0.20 THEN '3 15% to 19.9%' ELSE '4 20% or more' END AS bucket FROM ord) x
                GROUP BY bucket ORDER BY bucket""", a.toArray()).stream().map(m -> { Map<String, Object> r = new LinkedHashMap<>(); r.put("bucket", ((String) m.get("bucket")).substring(2)); r.put("orders", m.get("orders")); return r; }).toList());
        out.put("byMethod", jdbc.queryForList("""
                SELECT pd.method_group AS "group", CASE pd.method_group WHEN 'card' THEN 'Card' WHEN 'cash' THEN 'Cash' ELSE 'Other' END AS method,
                       count(*) AS payments, count(*) FILTER (WHERE pd.tip_amount > 0) AS tipped, coalesce(sum(pd.tip_amount), 0) AS tips,
                       coalesce(round(avg(pd.tip_amount) FILTER (WHERE pd.tip_amount > 0), 2), 0) AS "avgWhenTipped", coalesce(sum(pd.amount - pd.change_amount), 0) AS tendered
                FROM payment_details pd JOIN payment_headers ph ON ph.id = pd.payment_header_id JOIN orders o ON o.id = ph.order_id
                WHERE o.status = 'Paid'""" + w + " GROUP BY pd.method_group ORDER BY coalesce(sum(pd.tip_amount), 0) DESC", a.toArray()));
        return out;
    }
}
