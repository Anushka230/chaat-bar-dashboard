package com.chaatbar.dashboard.ingest;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;

/**
 * Imports the "Merchant System Details" workbook (the shop's devices) into merchant_devices and reads it back.
 * Step 1 stores each row's values as written; step 2 fills the derived columns (tidied type, external/internal flag).
 * A row identical to one already stored, or repeated in the file, is skipped.
 */
@Service
public class DeviceInventoryService {
    static final String C_SR = "Sr#", C_CAT = "Category", C_TYPE = "Device Type", C_DESC = "Device Description /Details (Merchant System)", C_HW = "Hardware Type";
    private static final Set<String> COLS = Set.of(C_SR, C_CAT, C_TYPE, C_DESC, C_HW);
    private static final List<String> REQUIRED = List.of(C_CAT, C_TYPE, C_DESC, C_HW);
    private static final int MAX_ERRORS = 25;

    public record Result(int imported, int skipped, int failed, List<String> errors, String summary) {}

    private final JdbcTemplate jdbc; private final TransactionTemplate tx;
    public DeviceInventoryService(JdbcTemplate jdbc, TransactionTemplate tx) { this.jdbc = jdbc; this.tx = tx; }

    /** True when some sheet of this (small) workbook has the device-list columns. Large POS exports are never scanned. */
    public boolean recognizes(byte[] bytes, String filename) {
        if (bytes.length > 2_000_000) return false;
        try {
            List<String> names = Sheets.sheetNames(bytes, filename);
            if (names.stream().anyMatch(n -> n.trim().equalsIgnoreCase("TblSaleOrderHeader") || n.trim().equalsIgnoreCase(CardTransactionService.SHEET))) return false;
            return sheetWithColumns(bytes, filename, names) != null;
        } catch (Exception e) { return false; }
    }

    private String sheetWithColumns(byte[] bytes, String filename, List<String> names) throws Exception {
        List<String> candidates = names.isEmpty() ? List.of("Sheet1") : names;   // legacy .xls: names are unknown, try the usual one
        for (String sheet : candidates) {
            boolean[] ok = {false};
            Sheets.scan(bytes, filename, Map.of(sheet, COLS), new Sheets.Listener() {
                @Override public void header(String key, Map<String, Integer> cols) { ok[0] = cols.keySet().containsAll(REQUIRED); }
                @Override public void row(String key, Sheets.Rec r) { }
            });
            if (ok[0]) return sheet;
        }
        return null;
    }

    static String tidy(String s) { return s == null ? "" : s.trim().replaceAll("\\s+", " "); }
    private static String sha256(String s) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8))); } catch (Exception e) { throw new IllegalStateException(e); }
    }

    public Result importSheet(byte[] bytes, String filename, long uploadId) throws Exception {
        String sheet = sheetWithColumns(bytes, filename, Sheets.sheetNames(bytes, filename));
        if (sheet == null) throw new IllegalArgumentException("No sheet with the columns " + String.join(", ", REQUIRED) + " was found.");
        List<Object[]> rows = new ArrayList<>(); List<String> errors = new ArrayList<>(); int[] failed = {0}, dupInFile = {0}; Set<String> seen = new HashSet<>();
        Sheets.scan(bytes, filename, Map.of(sheet, COLS), new Sheets.Listener() {
            @Override public void header(String key, Map<String, Integer> cols) { }
            @Override public void row(String key, Sheets.Rec r) {
                try {
                    String cat = r.s(C_CAT), type = r.s(C_TYPE), desc = r.s(C_DESC), hw = r.s(C_HW);
                    if (cat.isEmpty() && type.isEmpty() && desc.isEmpty() && hw.isEmpty()) return;      // blank line
                    if (cat.isEmpty() || type.isEmpty() || desc.isEmpty() || hw.isEmpty()) throw new IllegalArgumentException("Category, Device Type, Description and Hardware Type are all required");
                    String base = String.join("|", tidy(cat).toLowerCase(Locale.ROOT), tidy(type).toLowerCase(Locale.ROOT), tidy(desc).toLowerCase(Locale.ROOT), tidy(hw).toLowerCase(Locale.ROOT));
                    if (!seen.add(base)) { dupInFile[0]++; return; }
                    Integer sr = r.s(C_SR).isEmpty() ? null : (int) r.l(C_SR);
                    rows.add(new Object[]{uploadId, sr, cut(cat, 60), cut(type, 200), cut(desc, 300), cut(hw, 40), cut(tidy(type), 200), !tidy(hw).toLowerCase(Locale.ROOT).startsWith("internal"), sha256(base)});
                } catch (RuntimeException e) { failed[0]++; if (errors.size() < MAX_ERRORS) errors.add("row " + r.rowNum + ": " + e.getMessage()); }
            }
        });
        if (rows.isEmpty() && failed[0] == 0) throw new IllegalArgumentException("No devices were found in the sheet.");
        long[] before = new long[1], after = new long[1];
        tx.executeWithoutResult(st -> {
            before[0] = jdbc.queryForObject("SELECT count(*) FROM merchant_devices", Long.class);
            jdbc.batchUpdate("INSERT INTO merchant_devices(upload_id, sr_no, category, device_type, description, hardware_type, device_type_clean, is_external, row_key) VALUES (?,?,?,?,?,?,?,?,?) ON CONFLICT (row_key) DO NOTHING", rows);
            after[0] = jdbc.queryForObject("SELECT count(*) FROM merchant_devices", Long.class);
        });
        int imported = (int) (after[0] - before[0]), skipped = rows.size() - imported + dupInFile[0];
        return new Result(imported, skipped, failed[0], errors, String.format(Locale.US, "Merchant devices: %d imported, %d duplicate(s) skipped.", imported, skipped));
    }
    private static String cut(String s, int max) { return s.length() > max ? s.substring(0, max) : s; }

    public Map<String, Object> list() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("items", jdbc.queryForList("""
                SELECT id, sr_no AS "srNo", category, device_type_clean AS "deviceType", description, hardware_type AS "hardwareType", is_external AS "external"
                FROM merchant_devices ORDER BY category, coalesce(sr_no, 999999), id"""));
        out.put("summary", jdbc.queryForMap("SELECT count(*) AS total, count(*) FILTER (WHERE is_external) AS external, count(*) FILTER (WHERE NOT is_external) AS internal, count(DISTINCT category) AS categories FROM merchant_devices"));
        out.put("byCategory", jdbc.queryForList("SELECT category, count(*) AS devices FROM merchant_devices GROUP BY category ORDER BY count(*) DESC, category"));
        return out;
    }
}
