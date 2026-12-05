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
 * Every valid row of the sheet is imported with its original values; a row identical to one already stored (or repeated in the file) is a duplicate and is skipped.
 * Rows are stored in their own table, never in orders/payments, so no sales or payment figure can change. Importing the same line again is a no-op.
 */
@Service
public class CardTransactionService {
    public static final String SHEET = "Full Card Trans Data";
    private static final Set<String> COLS = Set.of("Detail #", "Cardholder Number", "Tokenized", "Tran Date", "Tran Amt", "Auth Code", "Tran Ref #", "Entry Mode", "Terminal ID", "Auth Amt", "Auth Date", "Network ID", "Voided", "Input Method");
    private static final List<String> REQUIRED = List.of("Cardholder Number", "Tran Date", "Tran Amt");
    private static final int MAX_ERRORS = 25;

    public record Result(int imported, int skipped, int failed, List<String> errors, String summary) {}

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
        List<Object[]> rows = new ArrayList<>(); List<String> errors = new ArrayList<>(); int[] failed = {0}, duplicateInFile = {0}; boolean[] header = {false}; Set<String> seen = new HashSet<>();
        {
            Sheets.scan(bytes, filename, Map.of(SHEET, COLS), new Sheets.Listener() {
                @Override public void header(String key, Map<String, Integer> cols) {
                    List<String> missing = REQUIRED.stream().filter(c -> !cols.containsKey(c)).toList();
                    if (!missing.isEmpty()) throw new IllegalArgumentException("Sheet \"" + SHEET + "\" is missing column(s): " + String.join(", ", missing));
                    header[0] = true;
                }
                @Override public void row(String key, Sheets.Rec r) {
                    try {
                        String card = maskCard(r.s("Cardholder Number"));
                        if (card.isEmpty()) return;
                        var ts = r.dt("Tran Date"); if (ts == null) throw new IllegalArgumentException("Tran Date is not a date");
                        BigDecimal amount = r.m("Tran Amt").setScale(2, RoundingMode.HALF_UP); var authDate = r.dt("Auth Date");
                        String base = String.join("|", r.s("Detail #"), card, ts.toLocalDate().toString(), amount.toPlainString(), r.s("Auth Code"), r.s("Tran Ref #"), r.s("Terminal ID"), r.s("Entry Mode"), r.s("Voided"));
                        if (!seen.add(base)) { duplicateInFile[0]++; return; }   // the same line twice in one file is one transaction
                        rows.add(new Object[]{uploadId, r.s("Detail #").isEmpty() ? null : (int) r.l("Detail #"), card, "Y".equalsIgnoreCase(r.s("Tokenized")), Date.valueOf(ts.toLocalDate()), amount,
                                nz(r.s("Auth Code"), 60), nz(r.s("Tran Ref #"), 60), nz(r.s("Entry Mode"), 120), nz(r.s("Terminal ID"), 60),
                                r.s("Auth Amt").isEmpty() ? null : r.m("Auth Amt").setScale(2, RoundingMode.HALF_UP), authDate == null ? null : Date.valueOf(authDate.toLocalDate()),
                                nz(r.s("Network ID"), 60), "Y".equalsIgnoreCase(r.s("Voided")), nz(r.s("Input Method"), 120), sha256(base + "#1")});
                    } catch (RuntimeException e) { failed[0]++; if (errors.size() < MAX_ERRORS) errors.add(SHEET + " row " + r.rowNum + ": " + e.getMessage()); }
                }
            });
        }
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
        refreshLinks();
        int imported = (int) (after[0] - before[0]), skipped = rows.size() - imported + duplicateInFile[0];
        return new Result(imported, skipped, failed[0], errors, String.format(Locale.US, "Card transactions: %d imported, %d duplicate(s) skipped.", imported, skipped));
    }

    // ------------------------------------------------------------------ reading
    private static final String COLUMNS = """
            c.id, detail_no AS "transactionId", c.card_number AS "cardNumber", to_char(tran_date, 'YYYY-MM-DD') AS "date", amount, auth_code AS "authCode", tran_ref AS "referenceNumber",
            entry_mode AS "entryMode", terminal_id AS "terminalId", auth_amount AS "authAmount", to_char(auth_date, 'YYYY-MM-DD') AS "authDate", network_id AS "networkId",
            tokenized, input_method AS "inputMethod", voided, CASE WHEN voided THEN 'Voided' ELSE 'Authorized' END AS status""";

    private static final String LINKS_SQL = """
INSERT INTO card_transaction_links (card_transaction_id, pos_order_id, pos_order_no, match_type, candidates, visits, loyalty)
SELECT c.id,
       CASE WHEN p.n = 1 THEN p.order_id END,
       CASE WHEN p.n = 1 THEN p.order_no END,
       CASE WHEN p.n = 1 THEN 'UNIQUE' WHEN p.n > 1 THEN 'AMBIGUOUS' ELSE 'NONE' END,
       coalesce(p.n, 0),
       coalesce(v.visits, 0),
       CASE WHEN coalesce(v.visits, 0) >= 5 THEN 'Loyal' WHEN coalesce(v.visits, 0) >= 2 THEN 'Repeat' ELSE 'New' END
FROM card_transactions c
LEFT JOIN (SELECT o.business_date AS d, pd.amount AS a, count(DISTINCT o.id) AS n, min(o.id) AS order_id, min(o.order_no) AS order_no
           FROM orders o JOIN payment_headers ph ON ph.order_id = o.id JOIN payment_details pd ON pd.payment_header_id = ph.id
           WHERE o.status = 'Paid' AND o.source <> 'WEB' AND pd.method_group = 'card' GROUP BY o.business_date, pd.amount) p ON p.d = c.tran_date AND p.a = c.amount
LEFT JOIN (SELECT card_number, count(*) AS visits FROM card_transactions WHERE NOT voided GROUP BY card_number) v ON v.card_number = c.card_number""";

    /** Step 2: rebuild the mapping (POS order match and loyalty) for every card transaction. Called after each card or POS upload. */
    public void refreshLinks() {
        tx.executeWithoutResult(st -> { jdbc.update("DELETE FROM card_transaction_links"); jdbc.update(LINKS_SQL); });
    }

    static final int REPEAT_FROM = 2, LOYAL_FROM = 5;
    private static final String LINK = " LEFT JOIN card_transaction_links l ON l.card_transaction_id = c.id ";
    private static final String LINK_COLS = ", coalesce(l.candidates, 0) AS \"posMatches\", l.pos_order_no AS \"posOrder\", coalesce(l.match_type, 'NONE') AS \"matchType\", coalesce(l.visits, 0) AS visits, coalesce(l.loyalty, 'New') AS loyalty";

    public Map<String, Object> list(int page, int size, String q, String from, String to, String loyalty, String match) {
        size = Math.max(1, Math.min(size, 200)); page = Math.max(0, page);
        StringBuilder where = new StringBuilder(" WHERE TRUE"); List<Object> args = new ArrayList<>();
        if (q != null && !q.isBlank()) { where.append(" AND (c.card_number ILIKE ? OR c.auth_code ILIKE ? OR c.tran_ref ILIKE ?)"); String like = "%" + q.trim().replace("%", "").replace("_", "") + "%"; args.add(like); args.add(like); args.add(like); }
        if (from != null && !from.isBlank()) { where.append(" AND c.tran_date >= ?"); args.add(Date.valueOf(from)); }
        if (to != null && !to.isBlank()) { where.append(" AND c.tran_date <= ?"); args.add(Date.valueOf(to)); }
        if ("repeat".equalsIgnoreCase(loyalty)) where.append(" AND coalesce(l.visits, 0) >= " + REPEAT_FROM);
        else if ("loyal".equalsIgnoreCase(loyalty)) where.append(" AND coalesce(l.visits, 0) >= " + LOYAL_FROM);
        if (match != null && List.of("UNIQUE", "AMBIGUOUS", "NONE").contains(match.toUpperCase())) { where.append(" AND coalesce(l.match_type, 'NONE') = ?"); args.add(match.toUpperCase()); }
        Map<String, Object> sum = jdbc.queryForMap("SELECT count(*) AS count, coalesce(sum(c.amount) FILTER (WHERE NOT c.voided), 0) AS \"authorizedTotal\", count(*) FILTER (WHERE c.voided) AS \"voidedCount\" FROM card_transactions c" + LINK + where, args.toArray());
        Map<String, Object> cust = jdbc.queryForMap("SELECT count(*) FILTER (WHERE visits >= " + REPEAT_FROM + ") AS \"repeatCards\", count(*) FILTER (WHERE visits >= " + LOYAL_FROM + ") AS \"loyalCards\", count(*) AS \"cards\" FROM (SELECT count(*) AS visits FROM card_transactions WHERE NOT voided GROUP BY card_number) t");
        List<Object> pageArgs = new ArrayList<>(args); pageArgs.add(size); pageArgs.add(page * size);
        List<Map<String, Object>> items = jdbc.queryForList("SELECT " + COLUMNS + LINK_COLS + " FROM card_transactions c " + LINK + where + " ORDER BY c.tran_date DESC, c.detail_no ASC NULLS LAST, c.id LIMIT ? OFFSET ?", pageArgs.toArray());
        Map<String, Object> out = new LinkedHashMap<>(); out.put("items", items); out.putAll(sum); out.putAll(cust); out.put("page", page); out.put("size", size);
        return out;
    }

    public Map<String, Object> get(long id) {
        List<Map<String, Object>> r = jdbc.queryForList("SELECT " + COLUMNS + LINK_COLS + " FROM card_transactions c " + LINK + " WHERE c.id = ?", id);
        if (r.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Card transaction not found");
        return r.get(0);
    }
}
