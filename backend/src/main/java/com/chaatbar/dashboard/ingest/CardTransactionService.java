package com.chaatbar.dashboard.ingest;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.Date;
import java.util.*;

/**
 * Imports credit-card transactions from the card processor's report and reads them back.
 * For this release exactly {@link #IMPORT_LIMIT} transactions are imported: the first valid rows of the sheet, in sheet order, with their original values.
 * Rows are stored in their own table, never in orders/payments, so no sales or payment figure can change. Importing the same line again is a no-op.
 */
@Service
public class CardTransactionService {
    public static final String SHEET = "Full Card Trans Data";
    public static final int IMPORT_LIMIT = 10;
    private static final Set<String> COLS = Set.of("Detail #", "Cardholder Number", "Tokenized", "Tran Date", "Tran Amt", "Auth Code", "Tran Ref #", "Entry Mode", "Terminal ID", "Auth Amt", "Auth Date", "Network ID", "Voided", "Input Method");
    private static final List<String> REQUIRED = List.of("Cardholder Number", "Tran Date", "Tran Amt");
    private static final int MAX_ERRORS = 25;

    public record Result(int imported, int skipped, int failed, List<String> errors, String summary) {}
    private static final class Stop extends RuntimeException { Stop() { super(null, null, false, false); } }   // ends the scan once enough rows were read

    private final JdbcTemplate jdbc; private final TransactionTemplate tx;
    public CardTransactionService(JdbcTemplate jdbc, TransactionTemplate tx) { this.jdbc = jdbc; this.tx = tx; }

    /** True when the workbook is the processor's card report rather than a POS sales export. */
    public boolean recognizes(byte[] bytes, String filename) {
        try { return Sheets.sheetNames(bytes, filename).stream().anyMatch(n -> n.trim().equalsIgnoreCase(SHEET)); } catch (Exception e) { return false; }
    }

    static String maskCard(String raw) {
        String s = raw == null ? "" : raw.trim().replaceAll("\\s+", "");
        if (s.matches("\\d{13,19}")) return s.substring(0, 6) + "......" + s.substring(s.length() - 4);
        return s.length() > 30 ? s.substring(0, 30) : s;
    }
    private static String nz(String s, int max) { return s == null || s.isEmpty() ? null : (s.length() > max ? s.substring(0, max) : s); }
    private static String sha256(String s) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8))); } catch (Exception e) { throw new IllegalStateException(e); }
    }

    public Result importReport(byte[] bytes, String filename, long uploadId, java.util.function.Consumer<String> progress) throws Exception {
        progress.accept("Reading the card transaction report…");
        List<Object[]> rows = new ArrayList<>(); List<String> errors = new ArrayList<>(); int[] failed = {0}; boolean[] header = {false}; Map<String, Integer> occurrence = new HashMap<>();
        try {
            Sheets.scan(bytes, filename, Map.of(SHEET, COLS), new Sheets.Listener() {
                @Override public void header(String key, Map<String, Integer> cols) {
                    List<String> missing = REQUIRED.stream().filter(c -> !cols.containsKey(c)).toList();
                    if (!missing.isEmpty()) throw new IllegalArgumentException("Sheet \"" + SHEET + "\" is missing column(s): " + String.join(", ", missing));
                    header[0] = true;
                }
                @Override public void row(String key, Sheets.Rec r) {
                    if (rows.size() >= IMPORT_LIMIT) throw new Stop();
                    try {
                        String card = maskCard(r.s("Cardholder Number"));
                        if (card.isEmpty()) return;
                        var ts = r.dt("Tran Date"); if (ts == null) throw new IllegalArgumentException("Tran Date is not a date");
                        BigDecimal amount = r.m("Tran Amt").setScale(2, RoundingMode.HALF_UP); var authDate = r.dt("Auth Date");
                        String base = String.join("|", r.s("Detail #"), card, ts.toLocalDate().toString(), amount.toPlainString(), r.s("Auth Code"), r.s("Tran Ref #"), r.s("Terminal ID"), r.s("Entry Mode"), r.s("Voided"));
                        int n = occurrence.merge(base, 1, Integer::sum);
                        rows.add(new Object[]{uploadId, r.s("Detail #").isEmpty() ? null : (int) r.l("Detail #"), card, "Y".equalsIgnoreCase(r.s("Tokenized")), Date.valueOf(ts.toLocalDate()), amount,
                                nz(r.s("Auth Code"), 60), nz(r.s("Tran Ref #"), 60), nz(r.s("Entry Mode"), 120), nz(r.s("Terminal ID"), 60),
                                r.s("Auth Amt").isEmpty() ? null : r.m("Auth Amt").setScale(2, RoundingMode.HALF_UP), authDate == null ? null : Date.valueOf(authDate.toLocalDate()),
                                nz(r.s("Network ID"), 60), "Y".equalsIgnoreCase(r.s("Voided")), nz(r.s("Input Method"), 120), sha256(base + "#" + n)});
                    } catch (RuntimeException e) { if (e instanceof Stop) throw e; failed[0]++; if (errors.size() < MAX_ERRORS) errors.add(SHEET + " row " + r.rowNum + ": " + e.getMessage()); }
                }
            });
        } catch (Stop done) { /* the first IMPORT_LIMIT valid rows were read */ }
        if (!header[0]) throw new IllegalArgumentException("Sheet \"" + SHEET + "\" was not found.");
        if (rows.isEmpty()) throw new IllegalArgumentException("No card transactions were found in \"" + SHEET + "\".");
        long[] before = new long[1], after = new long[1];
        tx.executeWithoutResult(st -> {
            before[0] = jdbc.queryForObject("SELECT count(*) FROM card_transactions", Long.class);
            jdbc.batchUpdate("""
                    INSERT INTO card_transactions(upload_id, detail_no, card_number, tokenized, tran_date, amount, auth_code, tran_ref, entry_mode, terminal_id, auth_amount, auth_date, network_id, voided, input_method, row_key)
                    VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?) ON CONFLICT (row_key) DO NOTHING""", rows);     // atomic "insert only if it does not exist yet"
            after[0] = jdbc.queryForObject("SELECT count(*) FROM card_transactions", Long.class);
        });
        int imported = (int) (after[0] - before[0]), skipped = rows.size() - imported;
        return new Result(imported, skipped, failed[0], errors, String.format(Locale.US, "Card transactions: %d imported, %d already present. This release imports only the first %d transactions of the sheet.", imported, skipped, IMPORT_LIMIT));
    }

    // ------------------------------------------------------------------ reading
    private static final String COLUMNS = """
            id, detail_no AS "transactionId", card_number AS "cardNumber", to_char(tran_date, 'YYYY-MM-DD') AS "date", amount, auth_code AS "authCode", tran_ref AS "referenceNumber",
            entry_mode AS "entryMode", terminal_id AS "terminalId", auth_amount AS "authAmount", to_char(auth_date, 'YYYY-MM-DD') AS "authDate", network_id AS "networkId",
            tokenized, input_method AS "inputMethod", voided, CASE WHEN voided THEN 'Voided' ELSE 'Authorized' END AS status""";

    public Map<String, Object> list() {
        List<Map<String, Object>> items = jdbc.queryForList("SELECT " + COLUMNS + " FROM card_transactions ORDER BY tran_date DESC, id LIMIT 200");
        Map<String, Object> sum = jdbc.queryForMap("SELECT count(*) AS count, coalesce(sum(amount) FILTER (WHERE NOT voided), 0) AS \"authorizedTotal\", count(*) FILTER (WHERE voided) AS \"voidedCount\" FROM card_transactions");
        Map<String, Object> out = new LinkedHashMap<>(); out.put("items", items); out.putAll(sum);
        return out;
    }

    public Map<String, Object> get(long id) {
        List<Map<String, Object>> r = jdbc.queryForList("SELECT " + COLUMNS + " FROM card_transactions WHERE id = ?", id);
        if (r.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Card transaction not found");
        return r.get(0);
    }
}
