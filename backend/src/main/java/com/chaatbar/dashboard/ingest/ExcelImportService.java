package com.chaatbar.dashboard.ingest;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.*;

/**
 * Imports the POS workbook (.xlsx / .xls) into PostgreSQL.
 *
 * Worksheets (matched by name, in any order): Tblfgitems, TblSaleOrderHeader, TblSaleOrderDetail,
 * TblSaleOrderPaymentHeader, TblSaleOrderPaymentDetail. Only the header sheet is mandatory.
 *
 * Every table is upserted on the POS's own GID, so re-importing the same or an updated workbook never duplicates rows and
 * never deletes history: rows that did not change are counted as skipped, new or changed rows as imported.
 * The whole import is one transaction; any failure rolls everything back.
 */
@Service
public class ExcelImportService {
    /** A problem with the workbook's content that the owner can act on; its message is shown as is. */
    static final class Invalid extends IllegalArgumentException { Invalid(String m) { super(m); } }

    public record Result(int imported, int skipped, int failed, List<String> errors, String summary) {}

    static final String ITEMS = "Tblfgitems", HEADER = "TblSaleOrderHeader", DETAIL = "TblSaleOrderDetail", PAYH = "TblSaleOrderPaymentHeader", PAYD = "TblSaleOrderPaymentDetail";
    private static final Map<String, List<String>> REQUIRED = Map.of(
            ITEMS, List.of("GID", "ButtonText", "Category", "UnitPrice"),
            HEADER, List.of("GID", "OrderDate", "OrderType", "OrderStatus", "TaxPercent", "DiscountAmount"),
            DETAIL, List.of("GID", "OrderGID", "ItemGID", "Qty", "UnitPrice", "CurrentStatus"),
            PAYH, List.of("GID", "OrderGID", "BillAmount", "TaxAmount", "TotalAmount"),
            PAYD, List.of("GID", "HeaderGID", "PaymentType", "Amount"));
    private static final Map<String, String> CHANNEL_OF = Map.of("Fast Sale", "Counter", "OpenTable", "Dine-in", "CarryOut", "Carry-out", "Carryout Ticket", "Carry-out", "DR", "Counter");
    // The workbook stores only numeric category codes; these names are inferred from the items in each code.
    static final Map<Integer, String> CATEGORY = Map.of(10, "Chaat", 8, "Mains", 618, "Snacks", 619, "Sandwiches", 621, "Coolers", 622, "Desserts", 628, "Drinks & Extras");
    private static final Set<String> STATUSES = Set.of("Paid", "Cancelled", "New");
    private static final int MAX_ERRORS = 25;

    record ItemRow(long gid, String name, Integer code, String category, BigDecimal price, boolean hot, boolean disabled) {}
    record OrderRow(long gid, String orderNo, LocalDateTime ts, String channel, String rawType, String status, BigDecimal discount, BigDecimal taxPct, String voidReason, String customerRef) {}
    record LineRow(long gid, long orderGid, long itemGid, BigDecimal qty, BigDecimal price, String status, String voidReason) {}
    record PayHeadRow(long gid, long orderGid, BigDecimal bill, BigDecimal tax, BigDecimal coupon, BigDecimal service, BigDecimal total) {}
    record PayDetRow(long gid, long headerGid, String method, String group, String cardType, BigDecimal amount, BigDecimal change, BigDecimal tip) {}

    private static final class Parsed {
        final List<ItemRow> items = new ArrayList<>(); final List<OrderRow> orders = new ArrayList<>(); final List<LineRow> lines = new ArrayList<>();
        final List<PayHeadRow> payHeads = new ArrayList<>(); final List<PayDetRow> payDets = new ArrayList<>();
        final List<String> errors = new ArrayList<>(); int failed;
        void fail(String sheet, int row, String why) { failed++; if (errors.size() < MAX_ERRORS) errors.add(sheet + " row " + row + ": " + why); }
    }

    private final JdbcTemplate jdbc; private final TransactionTemplate tx;
    public ExcelImportService(JdbcTemplate jdbc, TransactionTemplate tx) { this.jdbc = jdbc; this.tx = tx; }

    public Result importWorkbook(byte[] bytes, String filename, long uploadId, java.util.function.Consumer<String> progress) throws Exception {
        progress.accept("Reading the workbook…");
        Parsed p; long t0 = System.nanoTime();
        try { p = parse(bytes, filename); }
        catch (Invalid e) { throw e; }
        catch (Exception e) { throw new IllegalArgumentException("The file could not be read as an Excel workbook (is it corrupted or password-protected?)"); }
        double readSec = (System.nanoTime() - t0) / 1e9; long t1 = System.nanoTime();
        progress.accept(String.format(Locale.US, "Read %,d orders and %,d order lines in %.1fs. Saving to the database…", p.orders.size(), p.lines.size(), readSec));
        Result r = tx.execute(status -> persist(p, uploadId, progress));
        double saveSec = (System.nanoTime() - t1) / 1e9;
        return new Result(r.imported(), r.skipped(), r.failed(), r.errors(), r.summary() + String.format(Locale.US, " (read %.1fs, saved %.1fs)", readSec, saveSec));
    }

    // ------------------------------------------------------------------ parsing
    /** Required columns plus the optional ones we also use; every other column of the sheet is skipped while reading. */
    private static final Map<String, Set<String>> WANTED = new HashMap<>();
    static {
        REQUIRED.forEach((k, v) -> WANTED.put(k, new HashSet<>(v)));
        WANTED.get(ITEMS).addAll(List.of("HotItem", "Disabled"));
        WANTED.get(HEADER).addAll(List.of("OrderNo", "VoidReason", "CustomerGID"));
        WANTED.get(DETAIL).add("VoidReason");
        WANTED.get(PAYH).addAll(List.of("AllowedCouponAmount", "ServiceChargeAmount"));
        WANTED.get(PAYD).addAll(List.of("CardType", "ChangeAmount", "TipAmount"));
    }

    private Parsed parse(byte[] bytes, String filename) throws Exception {
        Parsed p = new Parsed(); Set<String> seen = new HashSet<>();
        Sheets.scan(bytes, filename, WANTED, new Sheets.Listener() {
            @Override public void header(String key, Map<String, Integer> cols) {
                List<String> missing = REQUIRED.get(key).stream().filter(c -> !cols.containsKey(c)).toList();
                if (!missing.isEmpty()) throw new Invalid("Worksheet " + key + " is missing required column(s): " + String.join(", ", missing));
                seen.add(key);
            }
            @Override public void row(String key, Sheets.Rec r) {
                try { handle(p, key, r); } catch (RuntimeException e) { p.fail(key, r.rowNum, e.getMessage()); }
            }
        });
        if (!seen.contains(HEADER)) throw new Invalid("Worksheet " + HEADER + " was not found. This does not look like a POS sales export.");
        if (p.orders.isEmpty()) throw new Invalid("No valid orders were found in " + HEADER + ".");
        return p;
    }

    private static void handle(Parsed p, String key, Sheets.Rec r) {
        switch (key) {
            case ITEMS -> p.items.add(new ItemRow(r.l("GID"), r.name("ButtonText", "Item " + r.l("GID")), (int) r.d("Category"), CATEGORY.getOrDefault((int) r.d("Category"), "Other"), r.m("UnitPrice"), r.d("HotItem") != 0, r.d("Disabled") != 0));
            case HEADER -> {
                LocalDateTime ts = r.dt("OrderDate"); String st = r.s("OrderStatus");
                if (r.l("GID") <= 0) throw new IllegalArgumentException("missing GID");
                if (ts == null) throw new IllegalArgumentException("OrderDate is not a valid date");
                if (!STATUSES.contains(st)) throw new IllegalArgumentException("unknown OrderStatus '" + st + "'");
                long cust = (long) r.d("CustomerGID");
                p.orders.add(new OrderRow(r.l("GID"), r.s("OrderNo"), ts, CHANNEL_OF.getOrDefault(r.s("OrderType"), "Counter"), r.s("OrderType"), st, r.m("DiscountAmount"), r.m("TaxPercent"), r.s("VoidReason").isEmpty() ? null : r.s("VoidReason"), cust > 0 ? String.valueOf(cust) : null));
            }
            case DETAIL -> {
                if (r.l("GID") <= 0 || r.l("OrderGID") <= 0 || r.l("ItemGID") <= 0) throw new IllegalArgumentException("missing GID / OrderGID / ItemGID");
                boolean isVoid = "Void".equals(r.s("CurrentStatus"));
                p.lines.add(new LineRow(r.l("GID"), r.l("OrderGID"), r.l("ItemGID"), r.m("Qty"), r.m("UnitPrice"), isVoid ? "Void" : "New", isVoid && !r.s("VoidReason").equals("New") && !r.s("VoidReason").isEmpty() ? r.s("VoidReason") : null));
            }
            case PAYH -> {
                if (r.l("GID") <= 0 || r.l("OrderGID") <= 0) throw new IllegalArgumentException("missing GID / OrderGID");
                p.payHeads.add(new PayHeadRow(r.l("GID"), r.l("OrderGID"), r.m("BillAmount"), r.m("TaxAmount"), r.m("AllowedCouponAmount"), r.m("ServiceChargeAmount"), r.m("TotalAmount")));
            }
            case PAYD -> {
                if (r.l("GID") <= 0 || r.l("HeaderGID") <= 0) throw new IllegalArgumentException("missing GID / HeaderGID");
                String m = r.s("PaymentType");
                p.payDets.add(new PayDetRow(r.l("GID"), r.l("HeaderGID"), m.isEmpty() ? "Unknown" : m, m.equals("CreditCard") ? "card" : m.equals("Cash") ? "cash" : "other", r.s("CardType").isEmpty() ? null : r.s("CardType"), r.m("Amount"), r.m("ChangeAmount"), r.m("TipAmount")));
            }
            default -> { }
        }
    }

    // ------------------------------------------------------------------ persistence
    // Rows are sent as PostgreSQL arrays (unnest) in chunks of CHUNK rows: one statement and one network round trip per chunk
    // instead of one per row. That is what keeps the import fast when the database is on another host (e.g. Render).
    private static final int CHUNK = 5000;

    /** Runs `sql` once per chunk, passing every column as an array. Returns {rows that were new or changed, rows skipped as unchanged}. */
    private int[] upsert(String sql, String[] pgTypes, List<Object[]> rows) {
        int changed = 0;
        for (int from = 0; from < rows.size(); from += CHUNK) {
            List<Object[]> part = rows.subList(from, Math.min(rows.size(), from + CHUNK));
            Integer n = jdbc.execute((java.sql.Connection c) -> {
                try (java.sql.PreparedStatement ps = c.prepareStatement(sql)) {
                    for (int col = 0; col < pgTypes.length; col++) {
                        Object[] values = new Object[part.size()];
                        for (int r = 0; r < values.length; r++) values[r] = part.get(r)[col];
                        ps.setArray(col + 1, c.createArrayOf(pgTypes[col], values));
                    }
                    return ps.executeUpdate();
                }
            });
            changed += n == null ? 0 : n;
        }
        return new int[]{changed, rows.size() - changed};
    }

    /** One statement may not touch the same key twice, so the last row for a key wins (a workbook should not repeat a GID anyway). */
    private static List<Object[]> distinct(List<Object[]> rows, int... keyCols) {
        Map<List<Object>, Object[]> m = new LinkedHashMap<>();
        for (Object[] r : rows) { List<Object> k = new ArrayList<>(); for (int c : keyCols) k.add(r[c]); m.put(k, r); }
        return new ArrayList<>(m.values());
    }

    private Map<Long, Long> idMap(String sql) { Map<Long, Long> m = new HashMap<>(); jdbc.query(sql, rs -> { m.put(rs.getLong(1), rs.getLong(2)); }); return m; }

    private Result persist(Parsed p, long uploadId, java.util.function.Consumer<String> progress) {
        int imported = 0, skipped = 0, failed = p.failed;
        StringBuilder summary = new StringBuilder(); int[] r;

        // products
        r = upsert("""
                INSERT INTO products(gid, name, category_code, category, unit_price, hot_item, disabled, row_hash)
                SELECT * FROM unnest(?::bigint[], ?::text[], ?::int[], ?::text[], ?::numeric[], ?::boolean[], ?::boolean[], ?::text[])
                ON CONFLICT (gid) DO UPDATE SET name=EXCLUDED.name, category_code=EXCLUDED.category_code, category=EXCLUDED.category, unit_price=EXCLUDED.unit_price,
                  hot_item=EXCLUDED.hot_item, disabled=EXCLUDED.disabled, row_hash=EXCLUDED.row_hash, updated_at=now()
                WHERE products.row_hash IS DISTINCT FROM EXCLUDED.row_hash""",
                new String[]{"int8", "text", "int4", "text", "numeric", "bool", "bool", "text"},
                distinct(p.items.stream().map(i -> new Object[]{i.gid(), i.name(), i.code(), i.category(), i.price(), i.hot(), i.disabled(), Hashing.md5(i.name(), i.code(), i.price(), i.hot(), i.disabled())}).toList(), 0));
        imported += r[0]; skipped += r[1]; summary.append("Products ").append(r[0]).append(" new/updated, ").append(r[1]).append(" unchanged. "); progress.accept("Saved products. Saving orders…");

        // orders (business date and hour are derived from the timestamp inside the database; the upload id is a number we generated)
        r = upsert(("""
                INSERT INTO orders(source, external_id, order_no, order_ts, business_date, hour_of_day, channel, order_type_raw, status, discount, tax_percent, void_reason, customer_ref, row_hash, import_id)
                SELECT 'EXCEL', x.ext, x.ono, x.ts::timestamp, x.ts::timestamp::date, extract(hour from x.ts::timestamp)::smallint, x.ch, x.raw, x.st, x.disc, x.tax, x.vr, x.cust, x.h, %d
                FROM unnest(?::text[], ?::text[], ?::text[], ?::text[], ?::text[], ?::text[], ?::numeric[], ?::numeric[], ?::text[], ?::text[], ?::text[])
                     AS x(ext, ono, ts, ch, raw, st, disc, tax, vr, cust, h)
                ON CONFLICT (source, external_id) DO UPDATE SET order_no=EXCLUDED.order_no, order_ts=EXCLUDED.order_ts, business_date=EXCLUDED.business_date, hour_of_day=EXCLUDED.hour_of_day,
                  channel=EXCLUDED.channel, order_type_raw=EXCLUDED.order_type_raw, status=EXCLUDED.status, discount=EXCLUDED.discount, tax_percent=EXCLUDED.tax_percent,
                  void_reason=EXCLUDED.void_reason, customer_ref=EXCLUDED.customer_ref, row_hash=EXCLUDED.row_hash, import_id=EXCLUDED.import_id, updated_at=now()
                WHERE orders.row_hash IS DISTINCT FROM EXCLUDED.row_hash""").formatted(uploadId),
                new String[]{"text", "text", "text", "text", "text", "text", "numeric", "numeric", "text", "text", "text"},
                distinct(p.orders.stream().map(o -> new Object[]{String.valueOf(o.gid()), o.orderNo(), o.ts().toString(), o.channel(), o.rawType(), o.status(), o.discount(), o.taxPct(), o.voidReason(), o.customerRef(),
                        Hashing.md5(o.orderNo(), o.ts(), o.rawType(), o.status(), o.discount(), o.taxPct(), o.voidReason(), o.customerRef())}).toList(), 0));
        imported += r[0]; skipped += r[1]; summary.append("Orders ").append(r[0]).append(" new/updated, ").append(r[1]).append(" unchanged. "); progress.accept("Saved orders. Saving order items…");
        Map<Long, Long> orderId = idMap("SELECT external_id::bigint, id FROM orders WHERE source='EXCEL' AND external_id ~ '^[0-9]+$'");

        // products referenced by lines but absent from the items sheet become placeholders (never dropped)
        Map<Long, Long> productId = idMap("SELECT gid, id FROM products WHERE gid IS NOT NULL");
        List<Object[]> placeholders = new ArrayList<>(); Set<Long> added = new HashSet<>();
        for (LineRow l : p.lines) if (!productId.containsKey(l.itemGid()) && added.add(l.itemGid())) placeholders.add(new Object[]{l.itemGid(), "Item " + l.itemGid(), "Other", "x"});
        if (!placeholders.isEmpty()) {
            upsert("INSERT INTO products(gid, name, category, row_hash) SELECT * FROM unnest(?::bigint[], ?::text[], ?::text[], ?::text[]) ON CONFLICT (gid) DO NOTHING", new String[]{"int8", "text", "text", "text"}, placeholders);
            productId = idMap("SELECT gid, id FROM products WHERE gid IS NOT NULL");
        }

        // order lines
        List<Object[]> lineArgs = new ArrayList<>(p.lines.size());
        for (LineRow l : p.lines) {
            Long oid = orderId.get(l.orderGid());
            if (oid == null) { failed++; if (p.errors.size() < MAX_ERRORS) p.errors.add(DETAIL + " GID " + l.gid() + ": order " + l.orderGid() + " not found"); continue; }
            lineArgs.add(new Object[]{oid, l.gid(), productId.get(l.itemGid()), l.qty(), l.price(), l.status(), l.voidReason()});
        }
        r = upsert("""
                INSERT INTO order_items(order_id, source_gid, product_id, qty, unit_price, status, void_reason)
                SELECT * FROM unnest(?::bigint[], ?::bigint[], ?::bigint[], ?::numeric[], ?::numeric[], ?::text[], ?::text[])
                ON CONFLICT (order_id, source_gid) DO UPDATE SET product_id=EXCLUDED.product_id, qty=EXCLUDED.qty, unit_price=EXCLUDED.unit_price, status=EXCLUDED.status, void_reason=EXCLUDED.void_reason
                WHERE (order_items.product_id, order_items.qty, order_items.unit_price, order_items.status, order_items.void_reason) IS DISTINCT FROM (EXCLUDED.product_id, EXCLUDED.qty, EXCLUDED.unit_price, EXCLUDED.status, EXCLUDED.void_reason)""",
                new String[]{"int8", "int8", "int8", "numeric", "numeric", "text", "text"}, distinct(lineArgs, 0, 1));
        imported += r[0]; skipped += r[1]; if (!p.lines.isEmpty()) summary.append("Order items ").append(r[0]).append(" new/updated, ").append(r[1]).append(" unchanged. "); progress.accept("Saved order items. Saving payments…");

        // payment headers
        List<Object[]> phArgs = new ArrayList<>();
        for (PayHeadRow h : p.payHeads) {
            Long oid = orderId.get(h.orderGid());
            if (oid == null) { failed++; if (p.errors.size() < MAX_ERRORS) p.errors.add(PAYH + " GID " + h.gid() + ": order " + h.orderGid() + " not found"); continue; }
            phArgs.add(new Object[]{oid, h.gid(), h.bill(), h.tax(), h.coupon(), h.service(), h.total()});
        }
        r = upsert("""
                INSERT INTO payment_headers(order_id, source_gid, bill_amount, tax_amount, coupon_amount, service_charge, total_amount)
                SELECT * FROM unnest(?::bigint[], ?::bigint[], ?::numeric[], ?::numeric[], ?::numeric[], ?::numeric[], ?::numeric[])
                ON CONFLICT (order_id, source_gid) DO UPDATE SET bill_amount=EXCLUDED.bill_amount, tax_amount=EXCLUDED.tax_amount, coupon_amount=EXCLUDED.coupon_amount, service_charge=EXCLUDED.service_charge, total_amount=EXCLUDED.total_amount
                WHERE (payment_headers.bill_amount, payment_headers.tax_amount, payment_headers.coupon_amount, payment_headers.service_charge, payment_headers.total_amount) IS DISTINCT FROM (EXCLUDED.bill_amount, EXCLUDED.tax_amount, EXCLUDED.coupon_amount, EXCLUDED.service_charge, EXCLUDED.total_amount)""",
                new String[]{"int8", "int8", "numeric", "numeric", "numeric", "numeric", "numeric"}, distinct(phArgs, 0, 1));
        imported += r[0]; skipped += r[1]; if (!p.payHeads.isEmpty()) summary.append("Payment headers ").append(r[0]).append(" new/updated, ").append(r[1]).append(" unchanged. ");
        Map<Long, Long> headerId = idMap("SELECT source_gid, id FROM payment_headers WHERE source_gid IS NOT NULL");

        // payment details
        List<Object[]> pdArgs = new ArrayList<>();
        for (PayDetRow d : p.payDets) {
            Long hid = headerId.get(d.headerGid());
            if (hid == null) { failed++; if (p.errors.size() < MAX_ERRORS) p.errors.add(PAYD + " GID " + d.gid() + ": payment header " + d.headerGid() + " not found"); continue; }
            pdArgs.add(new Object[]{hid, d.gid(), d.method(), d.group(), d.cardType(), d.amount(), d.change(), d.tip()});
        }
        r = upsert("""
                INSERT INTO payment_details(payment_header_id, source_gid, method, method_group, card_type, amount, change_amount, tip_amount)
                SELECT * FROM unnest(?::bigint[], ?::bigint[], ?::text[], ?::text[], ?::text[], ?::numeric[], ?::numeric[], ?::numeric[])
                ON CONFLICT (payment_header_id, source_gid) DO UPDATE SET method=EXCLUDED.method, method_group=EXCLUDED.method_group, card_type=EXCLUDED.card_type, amount=EXCLUDED.amount, change_amount=EXCLUDED.change_amount, tip_amount=EXCLUDED.tip_amount
                WHERE (payment_details.method, payment_details.card_type, payment_details.amount, payment_details.change_amount, payment_details.tip_amount) IS DISTINCT FROM (EXCLUDED.method, EXCLUDED.card_type, EXCLUDED.amount, EXCLUDED.change_amount, EXCLUDED.tip_amount)""",
                new String[]{"int8", "int8", "text", "text", "text", "numeric", "numeric", "numeric"}, distinct(pdArgs, 0, 1));
        imported += r[0]; skipped += r[1]; if (!p.payDets.isEmpty()) summary.append("Payment details ").append(r[0]).append(" new/updated, ").append(r[1]).append(" unchanged. ");

        if (p.failed > 0) summary.append(p.failed).append(" row(s) were invalid and skipped. ");
        return new Result(imported, skipped, failed, p.errors, summary.toString().trim());
    }
}
