package com.chaatbar.dashboard.ingest;

import com.github.pjfanning.xlsx.StreamingReader;
import org.apache.poi.hssf.usermodel.HSSFWorkbook;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.ByteArrayInputStream;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.*;
import java.util.function.Consumer;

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

    public Result importWorkbook(byte[] bytes, String filename, long uploadId) throws Exception {
        Parsed p;
        try { p = parse(bytes, filename); }
        catch (IllegalArgumentException e) { throw e; }
        catch (Exception e) { throw new IllegalArgumentException("The file could not be read as an Excel workbook (is it corrupted or password-protected?)"); }
        return tx.execute(status -> persist(p, uploadId));
    }

    // ------------------------------------------------------------------ parsing
    private Parsed parse(byte[] bytes, String filename) throws Exception {
        Parsed p = new Parsed();
        try (Workbook wb = open(bytes, filename)) {
            Set<String> seen = new HashSet<>();
            for (int i = 0; i < wb.getNumberOfSheets(); i++) {
                String name = wb.getSheetName(i);
                String key = REQUIRED.keySet().stream().filter(k -> k.equalsIgnoreCase(name.trim())).findFirst().orElse(null);
                if (key == null) continue;
                seen.add(key);
                Sheet sh = wb.getSheetAt(i);
                switch (key) {
                    case ITEMS -> read(sh, key, p, r -> p.items.add(new ItemRow(r.l("GID"), r.name("ButtonText", "Item " + r.l("GID")), (int) r.d("Category"), CATEGORY.getOrDefault((int) r.d("Category"), "Other"), r.m("UnitPrice"), r.d("HotItem") != 0, r.d("Disabled") != 0)));
                    case HEADER -> read(sh, key, p, r -> {
                        LocalDateTime ts = r.dt("OrderDate"); String st = r.s("OrderStatus");
                        if (r.l("GID") <= 0) throw new IllegalArgumentException("missing GID");
                        if (ts == null) throw new IllegalArgumentException("OrderDate is not a valid date");
                        if (!STATUSES.contains(st)) throw new IllegalArgumentException("unknown OrderStatus '" + st + "'");
                        long cust = (long) r.d("CustomerGID");
                        p.orders.add(new OrderRow(r.l("GID"), r.s("OrderNo"), ts, CHANNEL_OF.getOrDefault(r.s("OrderType"), "Counter"), r.s("OrderType"), st, r.m("DiscountAmount"), r.m("TaxPercent"), r.s("VoidReason").isEmpty() ? null : r.s("VoidReason"), cust > 0 ? String.valueOf(cust) : null));
                    });
                    case DETAIL -> read(sh, key, p, r -> {
                        if (r.l("GID") <= 0 || r.l("OrderGID") <= 0 || r.l("ItemGID") <= 0) throw new IllegalArgumentException("missing GID / OrderGID / ItemGID");
                        p.lines.add(new LineRow(r.l("GID"), r.l("OrderGID"), r.l("ItemGID"), r.m("Qty"), r.m("UnitPrice"), "Void".equals(r.s("CurrentStatus")) ? "Void" : "New", "Void".equals(r.s("CurrentStatus")) && !r.s("VoidReason").equals("New") ? r.s("VoidReason") : null));
                    });
                    case PAYH -> read(sh, key, p, r -> {
                        if (r.l("GID") <= 0 || r.l("OrderGID") <= 0) throw new IllegalArgumentException("missing GID / OrderGID");
                        p.payHeads.add(new PayHeadRow(r.l("GID"), r.l("OrderGID"), r.m("BillAmount"), r.m("TaxAmount"), r.m("AllowedCouponAmount"), r.m("ServiceChargeAmount"), r.m("TotalAmount")));
                    });
                    case PAYD -> read(sh, key, p, r -> {
                        if (r.l("GID") <= 0 || r.l("HeaderGID") <= 0) throw new IllegalArgumentException("missing GID / HeaderGID");
                        String m = r.s("PaymentType");
                        p.payDets.add(new PayDetRow(r.l("GID"), r.l("HeaderGID"), m.isEmpty() ? "Unknown" : m, m.equals("CreditCard") ? "card" : m.equals("Cash") ? "cash" : "other", r.s("CardType").isEmpty() ? null : r.s("CardType"), r.m("Amount"), r.m("ChangeAmount"), r.m("TipAmount")));
                    });
                    default -> { }
                }
            }
            if (!seen.contains(HEADER)) throw new IllegalArgumentException("Worksheet " + HEADER + " was not found. This does not look like a POS sales export.");
        }
        if (p.orders.isEmpty()) throw new IllegalArgumentException("No valid orders were found in " + HEADER + ".");
        return p;
    }

    private static Workbook open(byte[] bytes, String filename) throws Exception {
        if (filename.toLowerCase(Locale.ROOT).endsWith(".xls")) return new HSSFWorkbook(new ByteArrayInputStream(bytes));
        return StreamingReader.builder().rowCacheSize(200).bufferSize(8192).open(new ByteArrayInputStream(bytes));
    }

    private static void read(Sheet sh, String sheetName, Parsed p, Consumer<Rec> each) {
        Map<String, Integer> cols = null;
        for (Row row : sh) {
            if (cols == null) {
                Map<String, Integer> found = new HashMap<>();
                for (Cell c : row) if (c.getCellType() == CellType.STRING) found.put(c.getStringCellValue().trim(), c.getColumnIndex());
                cols = found;
                List<String> missing = REQUIRED.get(sheetName).stream().filter(c -> !found.containsKey(c)).toList();
                if (!missing.isEmpty()) throw new IllegalArgumentException("Worksheet " + sheetName + " is missing required column(s): " + String.join(", ", missing));
                continue;
            }
            try { each.accept(new Rec(cols, row)); } catch (RuntimeException e) { p.fail(sheetName, row.getRowNum() + 1, e.getMessage()); }
        }
    }

    private static final class Rec {
        private final Map<String, Integer> cols; private final Row row;
        Rec(Map<String, Integer> cols, Row row) { this.cols = cols; this.row = row; }
        private Cell c(String n) { Integer i = cols.get(n); return i == null ? null : row.getCell(i); }
        double d(String n) {
            Cell c = c(n); if (c == null) return 0;
            if (c.getCellType() == CellType.NUMERIC) return c.getNumericCellValue();
            if (c.getCellType() == CellType.STRING) { try { return Double.parseDouble(c.getStringCellValue().trim()); } catch (NumberFormatException e) { return 0; } }
            return 0;
        }
        long l(String n) { return (long) d(n); }
        BigDecimal m(String n) { double v = d(n); if (Double.isNaN(v) || Double.isInfinite(v)) throw new IllegalArgumentException(n + " is not a number"); return BigDecimal.valueOf(v).setScale(3, java.math.RoundingMode.HALF_UP); }
        String s(String n) {
            Cell c = c(n); if (c == null) return "";
            String v = switch (c.getCellType()) { case STRING -> c.getStringCellValue().trim(); case NUMERIC -> BigDecimal.valueOf(c.getNumericCellValue()).stripTrailingZeros().toPlainString(); default -> ""; };
            return v.equals("NULL") ? "" : v;
        }
        String name(String n, String fallback) { String v = s(n); return v.isEmpty() ? fallback : v; }
        LocalDateTime dt(String n) { Cell c = c(n); if (c == null) return null; try { return c.getLocalDateTimeCellValue(); } catch (Exception e) { return null; } }
    }

    // ------------------------------------------------------------------ persistence
    private int[] batch(String sql, List<Object[]> rows) {
        if (rows.isEmpty()) return new int[0];
        int[][] r = jdbc.batchUpdate(sql, rows, 1000, (ps, a) -> { for (int i = 0; i < a.length; i++) ps.setObject(i + 1, a[i]); });
        return Arrays.stream(r).flatMapToInt(Arrays::stream).toArray();
    }
    private static int count(int[] r, boolean changed) { int n = 0; for (int x : r) if ((x != 0) == changed) n++; return n; }
    private Map<Long, Long> idMap(String sql) { Map<Long, Long> m = new HashMap<>(); jdbc.query(sql, rs -> { m.put(rs.getLong(1), rs.getLong(2)); }); return m; }

    private Result persist(Parsed p, long uploadId) {
        int imported = 0, skipped = 0, failed = p.failed; List<String> notes = new ArrayList<>();
        StringBuilder summary = new StringBuilder();

        // products
        int[] r = batch("""
                INSERT INTO products(gid, name, category_code, category, unit_price, hot_item, disabled, row_hash) VALUES (?,?,?,?,?,?,?,?)
                ON CONFLICT (gid) DO UPDATE SET name=EXCLUDED.name, category_code=EXCLUDED.category_code, category=EXCLUDED.category, unit_price=EXCLUDED.unit_price,
                  hot_item=EXCLUDED.hot_item, disabled=EXCLUDED.disabled, row_hash=EXCLUDED.row_hash, updated_at=now()
                WHERE products.row_hash IS DISTINCT FROM EXCLUDED.row_hash""",
                p.items.stream().map(i -> new Object[]{i.gid(), i.name(), i.code(), i.category(), i.price(), i.hot(), i.disabled(), Hashing.md5(i.name(), i.code(), i.price(), i.hot(), i.disabled())}).toList());
        imported += count(r, true); skipped += count(r, false); summary.append("Products ").append(count(r, true)).append(" new/updated, ").append(count(r, false)).append(" unchanged. ");

        // orders
        r = batch("""
                INSERT INTO orders(source, external_id, order_no, order_ts, business_date, hour_of_day, channel, order_type_raw, status, discount, tax_percent, void_reason, customer_ref, row_hash, import_id)
                VALUES ('EXCEL',?,?,?,?,?,?,?,?,?,?,?,?,?,?)
                ON CONFLICT (source, external_id) DO UPDATE SET order_no=EXCLUDED.order_no, order_ts=EXCLUDED.order_ts, business_date=EXCLUDED.business_date, hour_of_day=EXCLUDED.hour_of_day,
                  channel=EXCLUDED.channel, order_type_raw=EXCLUDED.order_type_raw, status=EXCLUDED.status, discount=EXCLUDED.discount, tax_percent=EXCLUDED.tax_percent,
                  void_reason=EXCLUDED.void_reason, customer_ref=EXCLUDED.customer_ref, row_hash=EXCLUDED.row_hash, import_id=EXCLUDED.import_id, updated_at=now()
                WHERE orders.row_hash IS DISTINCT FROM EXCLUDED.row_hash""",
                p.orders.stream().map(o -> new Object[]{String.valueOf(o.gid()), o.orderNo(), o.ts(), o.ts().toLocalDate(), o.ts().getHour(), o.channel(), o.rawType(), o.status(), o.discount(), o.taxPct(), o.voidReason(), o.customerRef(),
                        Hashing.md5(o.orderNo(), o.ts(), o.rawType(), o.status(), o.discount(), o.taxPct(), o.voidReason(), o.customerRef()), uploadId}).toList());
        imported += count(r, true); skipped += count(r, false); summary.append("Orders ").append(count(r, true)).append(" new/updated, ").append(count(r, false)).append(" unchanged. ");
        Map<Long, Long> orderId = idMap("SELECT external_id::bigint, id FROM orders WHERE source='EXCEL' AND external_id ~ '^[0-9]+$'");

        // products referenced by lines but absent from the items sheet become placeholders (never dropped)
        Set<Long> known = new HashSet<>(idMap("SELECT gid, id FROM products WHERE gid IS NOT NULL").keySet());
        List<Object[]> placeholders = new ArrayList<>(); Set<Long> added = new HashSet<>();
        for (LineRow l : p.lines) if (!known.contains(l.itemGid()) && added.add(l.itemGid())) placeholders.add(new Object[]{l.itemGid(), "Item " + l.itemGid(), "Other", "x"});
        batch("INSERT INTO products(gid, name, category, row_hash) VALUES (?,?,?,?) ON CONFLICT (gid) DO NOTHING", placeholders);
        Map<Long, Long> productId = idMap("SELECT gid, id FROM products WHERE gid IS NOT NULL");

        // order lines
        List<Object[]> lineArgs = new ArrayList<>(p.lines.size());
        for (LineRow l : p.lines) {
            Long oid = orderId.get(l.orderGid());
            if (oid == null) { failed++; if (p.errors.size() < MAX_ERRORS) p.errors.add(DETAIL + " GID " + l.gid() + ": order " + l.orderGid() + " not found"); continue; }
            lineArgs.add(new Object[]{oid, l.gid(), productId.get(l.itemGid()), l.qty(), l.price(), l.status(), l.voidReason()});
        }
        r = batch("""
                INSERT INTO order_items(order_id, source_gid, product_id, qty, unit_price, status, void_reason) VALUES (?,?,?,?,?,?,?)
                ON CONFLICT (order_id, source_gid) DO UPDATE SET product_id=EXCLUDED.product_id, qty=EXCLUDED.qty, unit_price=EXCLUDED.unit_price, status=EXCLUDED.status, void_reason=EXCLUDED.void_reason
                WHERE (order_items.product_id, order_items.qty, order_items.unit_price, order_items.status, order_items.void_reason) IS DISTINCT FROM (EXCLUDED.product_id, EXCLUDED.qty, EXCLUDED.unit_price, EXCLUDED.status, EXCLUDED.void_reason)""", lineArgs);
        imported += count(r, true); skipped += count(r, false); if (!p.lines.isEmpty()) summary.append("Order items ").append(count(r, true)).append(" new/updated, ").append(count(r, false)).append(" unchanged. ");

        // payment headers
        List<Object[]> phArgs = new ArrayList<>();
        for (PayHeadRow h : p.payHeads) {
            Long oid = orderId.get(h.orderGid());
            if (oid == null) { failed++; if (p.errors.size() < MAX_ERRORS) p.errors.add(PAYH + " GID " + h.gid() + ": order " + h.orderGid() + " not found"); continue; }
            phArgs.add(new Object[]{oid, h.gid(), h.bill(), h.tax(), h.coupon(), h.service(), h.total()});
        }
        r = batch("""
                INSERT INTO payment_headers(order_id, source_gid, bill_amount, tax_amount, coupon_amount, service_charge, total_amount) VALUES (?,?,?,?,?,?,?)
                ON CONFLICT (order_id, source_gid) DO UPDATE SET bill_amount=EXCLUDED.bill_amount, tax_amount=EXCLUDED.tax_amount, coupon_amount=EXCLUDED.coupon_amount, service_charge=EXCLUDED.service_charge, total_amount=EXCLUDED.total_amount
                WHERE (payment_headers.bill_amount, payment_headers.tax_amount, payment_headers.coupon_amount, payment_headers.service_charge, payment_headers.total_amount) IS DISTINCT FROM (EXCLUDED.bill_amount, EXCLUDED.tax_amount, EXCLUDED.coupon_amount, EXCLUDED.service_charge, EXCLUDED.total_amount)""", phArgs);
        imported += count(r, true); skipped += count(r, false); if (!p.payHeads.isEmpty()) summary.append("Payment headers ").append(count(r, true)).append(" new/updated, ").append(count(r, false)).append(" unchanged. ");
        Map<Long, Long> headerId = idMap("SELECT source_gid, id FROM payment_headers WHERE source_gid IS NOT NULL");

        // payment details
        List<Object[]> pdArgs = new ArrayList<>();
        for (PayDetRow d : p.payDets) {
            Long hid = headerId.get(d.headerGid());
            if (hid == null) { failed++; if (p.errors.size() < MAX_ERRORS) p.errors.add(PAYD + " GID " + d.gid() + ": payment header " + d.headerGid() + " not found"); continue; }
            pdArgs.add(new Object[]{hid, d.gid(), d.method(), d.group(), d.cardType(), d.amount(), d.change(), d.tip()});
        }
        r = batch("""
                INSERT INTO payment_details(payment_header_id, source_gid, method, method_group, card_type, amount, change_amount, tip_amount) VALUES (?,?,?,?,?,?,?,?)
                ON CONFLICT (payment_header_id, source_gid) DO UPDATE SET method=EXCLUDED.method, method_group=EXCLUDED.method_group, card_type=EXCLUDED.card_type, amount=EXCLUDED.amount, change_amount=EXCLUDED.change_amount, tip_amount=EXCLUDED.tip_amount
                WHERE (payment_details.method, payment_details.card_type, payment_details.amount, payment_details.change_amount, payment_details.tip_amount) IS DISTINCT FROM (EXCLUDED.method, EXCLUDED.card_type, EXCLUDED.amount, EXCLUDED.change_amount, EXCLUDED.tip_amount)""", pdArgs);
        imported += count(r, true); skipped += count(r, false); if (!p.payDets.isEmpty()) summary.append("Payment details ").append(count(r, true)).append(" new/updated, ").append(count(r, false)).append(" unchanged. ");

        if (p.failed > 0) summary.append(p.failed).append(" row(s) were invalid and skipped. ");
        return new Result(imported, skipped, failed, p.errors, summary.toString().trim());
    }
}
