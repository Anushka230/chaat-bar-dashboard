package com.chaatbar.dashboard;

import com.github.pjfanning.xlsx.StreamingReader;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;

import java.io.InputStream;
import java.time.LocalDateTime;
import java.util.*;
import java.util.function.Consumer;

/**
 * Turns POS data into the pre-aggregated dataset the dashboard consumes.
 *
 * Two phases so that live POS orders / documents can be merged cheaply:
 *  1. {@link #parse} reads the five workbook sheets once (slow, ~25 s for the 10 MB export) into {@link Parsed};
 *  2. {@link #assemble} aggregates Parsed + POS-pushed orders + uploaded documents (fast, rebuilt on every change).
 *
 * Rules: revenue comes only from orders in status "Paid", using payment amounts (total = bill + tax).
 * "New" tickets (never settled) and "Cancelled" orders are counted separately.
 */
public final class DatasetBuilder {
    private static final String[] CHANNELS = {"Counter", "Dine-in", "Carry-out"};
    private static final Map<String, String> CHANNEL_OF = Map.of(
            "Fast Sale", "Counter", "OpenTable", "Dine-in", "CarryOut", "Carry-out", "Carryout Ticket", "Carry-out", "DR", "Counter");
    // The workbook only stores numeric category codes; names are inferred from the items in each code.
    private static final Map<Integer, String> CATEGORY = Map.of(
            10, "Chaat", 8, "Mains", 618, "Snacks", 619, "Sandwiches", 621, "Coolers", 622, "Desserts", 628, "Drinks & Extras");
    private static final long SYNTH_ITEM_BASE = 100_000L;   // ids for items that only exist in live POS orders
    private static final long PAIR_KEY = 10_000_000L;

    private DatasetBuilder() {}

    static final class Order { String date; int hour; String type, status, voidReason; double discount, taxPct;
        double bill, tax, total, cash, card, other, tip; }
    private static final class Day { int n, cx, open; double net, tax, gross, disc, tip, cash, card, oth;
        final int[] tn = new int[3]; final double[] tr = new double[3]; }

    /** Everything read from the workbook, kept in memory so assemble() never re-reads the file. */
    public static final class Parsed {
        final Map<Long, Order> orders = new HashMap<>();
        final Map<String, Integer> sheetRows = new LinkedHashMap<>();
        final Map<Long, Object[]> itemInfo = new HashMap<>();
        final List<Map<String, Object>> menu = new ArrayList<>();
        final Map<Double, Integer> taxRates = new TreeMap<>();
        final List<double[]> lines = new ArrayList<>();   // orderGid, itemGid, qty, unitPrice, isVoid
        String source;
        public int orderCount() { return orders.size(); }
    }

    public static Parsed parse(InputStream xlsx, String sourceName) throws Exception {
        Parsed p = new Parsed(); p.source = sourceName;
        Map<Long, Long> payHeaderToOrder = new HashMap<>();
        try (Workbook wb = StreamingReader.builder().rowCacheSize(200).bufferSize(8192).open(xlsx)) {
            p.sheetRows.put("Tblfgitems", read(wb, "Tblfgitems", r -> {
                long gid = (long) r.d("GID"); int cat = (int) r.d("Category");
                String name = r.s("ButtonText"); if (name.isBlank() || name.equals("NULL")) name = "Item " + gid;
                String cn = CATEGORY.getOrDefault(cat, "Other");
                p.itemInfo.put(gid, new Object[]{name, cn});
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("name", name); m.put("cat", cn); m.put("price", r2(r.d("UnitPrice")));
                m.put("hot", r.d("HotItem") != 0); m.put("off", r.d("Disabled") != 0); p.menu.add(m);
            }));
            p.sheetRows.put("TblSaleOrderHeader", read(wb, "TblSaleOrderHeader", r -> {
                LocalDateTime dt = r.dt("OrderDate"); if (dt == null) return;
                Order o = new Order(); o.date = dt.toLocalDate().toString(); o.hour = dt.getHour();
                o.type = CHANNEL_OF.getOrDefault(r.s("OrderType"), "Counter"); o.status = r.s("OrderStatus");
                o.voidReason = r.s("VoidReason"); o.discount = r.d("DiscountAmount"); o.taxPct = r.d("TaxPercent");
                p.orders.put((long) r.d("GID"), o); p.taxRates.merge(o.taxPct, 1, Integer::sum);
            }));
            p.sheetRows.put("TblSaleOrderDetail", read(wb, "TblSaleOrderDetail", r ->
                    p.lines.add(new double[]{r.d("OrderGID"), r.d("ItemGID"), r.d("Qty"), r.d("UnitPrice"), r.s("CurrentStatus").equals("Void") ? 1 : 0})));
            p.sheetRows.put("TblSaleOrderPaymentHeader", read(wb, "TblSaleOrderPaymentHeader", r -> {
                long hg = (long) r.d("GID"), og = (long) r.d("OrderGID"); payHeaderToOrder.put(hg, og);
                Order o = p.orders.get(og); if (o == null) return;
                o.bill += r.d("BillAmount"); o.tax += r.d("TaxAmount"); o.total += r.d("TotalAmount");
            }));
            p.sheetRows.put("TblSaleOrderPaymentDetail", read(wb, "TblSaleOrderPaymentDetail", r -> {
                Long og = payHeaderToOrder.get((long) r.d("HeaderGID")); if (og == null) return;
                Order o = p.orders.get(og); if (o == null) return;
                double net = r.d("Amount") - r.d("ChangeAmount"); String pt = r.s("PaymentType");
                if (pt.equals("CreditCard")) o.card += net; else if (pt.equals("Cash")) o.cash += net; else o.other += net;
                o.tip += r.d("TipAmount");
            }));
        }
        if (p.orders.isEmpty()) throw new IllegalArgumentException("No orders found in TblSaleOrderHeader");
        return p;
    }

    /** Aggregates the parsed workbook together with live POS orders and uploaded documents. */
    public static Map<String, Object> assemble(Parsed p, List<PosOrder> pushed, List<Doc> docs, List<ImportEvent> history) {
        Map<Long, Order> orders = new HashMap<>(p.orders);
        List<double[]> lines = new ArrayList<>(p.lines);
        Map<Long, Object[]> itemInfo = new HashMap<>(p.itemInfo);
        Map<String, Long> itemByName = new HashMap<>();
        itemInfo.forEach((g, inf) -> itemByName.putIfAbsent(((String) inf[0]).toLowerCase(), g));
        long nextItem = SYNTH_ITEM_BASE, nextOrder = -1;
        for (PosOrder po : pushed) {
            Order o = po.toOrder(); if (o == null) continue;
            long og = nextOrder--; orders.put(og, o);
            if (po.lines() != null) for (PosOrder.Line l : po.lines()) {
                if (l.name() == null || l.name().isBlank()) continue;
                Long ig = itemByName.get(l.name().trim().toLowerCase());
                if (ig == null) { ig = nextItem++; itemByName.put(l.name().trim().toLowerCase(), ig);
                    itemInfo.put(ig, new Object[]{l.name().trim(), l.category() == null || l.category().isBlank() ? "Other" : l.category().trim()}); }
                lines.add(new double[]{og, ig, l.qty() <= 0 ? 1 : l.qty(), l.unitPrice(), l.voided() ? 1 : 0});
            }
        }

        TreeMap<String, Day> daily = new TreeMap<>();
        Map<String, double[]> hourly = new TreeMap<>();
        Map<String, Integer> cancelReasons = new TreeMap<>(); int cancelled = 0;
        for (Order o : orders.values()) {
            Day d = daily.computeIfAbsent(o.date, k -> new Day());
            switch (o.status) {
                case "Cancelled" -> { d.cx++; cancelled++; cancelReasons.merge(o.voidReason == null || o.voidReason.isBlank() || o.voidReason.equals("NULL") ? "Unspecified" : o.voidReason, 1, Integer::sum); }
                case "New" -> d.open++;
                case "Paid" -> {
                    d.n++; d.net += o.bill; d.tax += o.tax; d.gross += o.total; d.disc += o.discount; d.tip += o.tip;
                    d.cash += o.cash; d.card += o.card; d.oth += o.other;
                    int ci = Arrays.asList(CHANNELS).indexOf(o.type); d.tn[ci]++; d.tr[ci] += o.total;
                    double[] h = hourly.computeIfAbsent(o.date + "|" + o.hour, k -> new double[2]); h[0]++; h[1] += o.total;
                }
                default -> { }
            }
        }
        if (daily.isEmpty()) throw new IllegalStateException("No orders");

        int voidLines = 0; double voidValue = 0;
        TreeSet<Long> soldItems = new TreeSet<>();
        Map<Long, Set<Long>> perOrderItems = new HashMap<>();
        Map<Long, Double> perOrderQty = new HashMap<>();
        for (double[] l : lines) {
            long og = (long) l[0], ig = (long) l[1]; Order o = orders.get(og);
            if (l[4] == 1) { voidLines++; voidValue += l[2] * l[3]; continue; }
            if (o == null || !o.status.equals("Paid")) continue;
            soldItems.add(ig);
            perOrderItems.computeIfAbsent(og, k -> new HashSet<>()).add(ig);
            perOrderQty.merge(og, l[2], Double::sum);
        }
        Map<Long, Integer> idx = new HashMap<>(); List<List<String>> items = new ArrayList<>();
        for (long g : soldItems) { idx.put(g, items.size()); Object[] inf = itemInfo.getOrDefault(g, new Object[]{"Item " + g, "Other"}); items.add(List.of((String) inf[0], (String) inf[1])); }
        Map<String, double[]> itemDay = new TreeMap<>();
        for (double[] l : lines) {
            if (l[4] == 1) continue; Order o = orders.get((long) l[0]); if (o == null || !o.status.equals("Paid")) continue;
            double[] a = itemDay.computeIfAbsent(o.date + "|" + idx.get((long) l[1]), k -> new double[2]); a[0] += l[2]; a[1] += l[2] * l[3];
        }
        Map<Long, Integer> pairCounts = new HashMap<>();
        for (Set<Long> its : perOrderItems.values()) {
            List<Long> s = new ArrayList<>(its); Collections.sort(s);
            if (s.size() < 2 || s.size() > 12) continue;
            for (int i = 0; i < s.size(); i++) for (int j = i + 1; j < s.size(); j++) pairCounts.merge(s.get(i) * PAIR_KEY + s.get(j), 1, Integer::sum);
        }
        List<Map.Entry<Long, Integer>> topPairs = new ArrayList<>(pairCounts.entrySet());
        topPairs.sort((x, y) -> !y.getValue().equals(x.getValue()) ? y.getValue() - x.getValue() : Long.compare(x.getKey(), y.getKey()));
        List<Object> pairs = new ArrayList<>();
        for (var e : topPairs.subList(0, Math.min(12, topPairs.size()))) {
            long a = e.getKey() / PAIR_KEY, b = e.getKey() % PAIR_KEY;
            pairs.add(List.of(items.get(idx.get(a)).get(0), items.get(idx.get(b)).get(0), e.getValue()));
        }
        TreeMap<Integer, Integer> dist = new TreeMap<>(); double sumQty = 0;
        for (double q : perOrderQty.values()) { dist.merge((int) Math.min(8, q), 1, Integer::sum); sumQty += q; }
        Map<String, Object> basket = new LinkedHashMap<>();
        basket.put("avg_items", r2(perOrderQty.isEmpty() ? 0 : sumQty / perOrderQty.size()));
        Map<String, Integer> distOut = new LinkedHashMap<>(); dist.forEach((k, v) -> distOut.put(String.valueOf(k), v)); basket.put("dist", distOut);

        Map<String, Object> dailyOut = new LinkedHashMap<>();
        daily.forEach((date, d) -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("n", d.n); m.put("net", r2(d.net)); m.put("tax", r2(d.tax)); m.put("gross", r2(d.gross)); m.put("disc", r2(d.disc)); m.put("tip", r2(d.tip));
            m.put("cash", r2(d.cash)); m.put("card", r2(d.card)); m.put("oth", r2(d.oth));
            Map<String, Object> t = new LinkedHashMap<>();
            for (int i = 0; i < 3; i++) t.put(CHANNELS[i], List.of(d.tn[i], r2(d.tr[i])));
            m.put("t", t); m.put("cx", d.cx); m.put("open", d.open); dailyOut.put(date, m);
        });
        List<Object> hourlyOut = new ArrayList<>();
        hourly.forEach((k, v) -> { String[] s = k.split("\\|"); hourlyOut.add(List.of(s[0], Integer.parseInt(s[1]), (int) v[0], r2(v[1]))); });
        List<Object> isales = new ArrayList<>();
        itemDay.forEach((k, v) -> { String[] s = k.split("\\|"); isales.add(List.of(s[0], Integer.parseInt(s[1]), (long) v[0], r2(v[1]))); });

        Map<String, Object> voids = new LinkedHashMap<>();
        voids.put("cancelled", cancelled); voids.put("reasons", sortByValueDesc(cancelReasons));
        voids.put("void_lines", voidLines); voids.put("void_line_value", r2(voidValue));

        Map<String, Object> meta = new LinkedHashMap<>();
        meta.put("business", "The Chaat Bar"); meta.put("source", p.source);
        meta.put("first", daily.firstKey()); meta.put("last", daily.lastKey());
        Map<String, Integer> tr = new LinkedHashMap<>(); p.taxRates.entrySet().stream().sorted((a, b) -> b.getValue() - a.getValue()).forEach(e -> tr.put(String.valueOf(e.getKey()), e.getValue()));
        meta.put("tax_rates", tr); meta.put("rows", p.sheetRows);

        Map<String, Object> sources = new LinkedHashMap<>();
        sources.put("workbookOrders", p.orders.size()); sources.put("posOrders", pushed.size()); sources.put("documents", docs.size());

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("meta", meta); out.put("daily", dailyOut); out.put("hourly", hourlyOut); out.put("items", items); out.put("isales", isales);
        out.put("pairs", pairs); out.put("basket", basket); out.put("voids", voids); out.put("menu", p.menu);
        out.put("sources", sources); out.put("docs", docs); out.put("imports", history);
        return out;
    }

    /** Convenience for tests / tooling: parse + assemble with no extras. */
    public static Map<String, Object> build(InputStream xlsx, String sourceName) throws Exception {
        return assemble(parse(xlsx, sourceName), List.of(), List.of(), List.of());
    }

    private static Map<String, Integer> sortByValueDesc(Map<String, Integer> m) {
        Map<String, Integer> r = new LinkedHashMap<>();
        m.entrySet().stream().sorted((a, b) -> b.getValue() - a.getValue()).forEach(e -> r.put(e.getKey(), e.getValue()));
        return r;
    }
    static double r2(double v) { return Math.round(v * 100.0) / 100.0; }

    // ---------------- sheet reading helpers ----------------
    private static final class Rec {
        private final Map<String, Integer> cols; private final Row row;
        Rec(Map<String, Integer> cols, Row row) { this.cols = cols; this.row = row; }
        private Cell c(String name) { Integer i = cols.get(name); return i == null ? null : row.getCell(i); }
        double d(String name) {
            Cell c = c(name); if (c == null) return 0;
            if (c.getCellType() == CellType.NUMERIC) return c.getNumericCellValue();
            if (c.getCellType() == CellType.STRING) { try { return Double.parseDouble(c.getStringCellValue().trim()); } catch (NumberFormatException e) { return 0; } }
            return 0;
        }
        String s(String name) {
            Cell c = c(name); if (c == null) return "";
            return switch (c.getCellType()) { case STRING -> c.getStringCellValue().trim(); case NUMERIC -> String.valueOf(c.getNumericCellValue()); default -> ""; };
        }
        LocalDateTime dt(String name) { Cell c = c(name); if (c == null) return null; try { return c.getLocalDateTimeCellValue(); } catch (Exception e) { return null; } }
    }

    private static int read(Workbook wb, String sheetName, Consumer<Rec> each) {
        Sheet sh = wb.getSheet(sheetName);
        if (sh == null) throw new IllegalArgumentException("Missing sheet: " + sheetName);
        Map<String, Integer> cols = null; int n = 0;
        for (Row row : sh) {
            if (cols == null) {
                cols = new HashMap<>();
                for (Cell c : row) if (c.getCellType() == CellType.STRING) cols.put(c.getStringCellValue().trim(), c.getColumnIndex());
                continue;
            }
            each.accept(new Rec(cols, row)); n++;
        }
        return n;
    }
}
