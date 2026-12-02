package com.chaatbar.dashboard.invoice;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Heuristic extraction of invoice / receipt fields from text. A field that cannot be found stays null and is reported in
 * {@code warnings}: nothing is guessed or invented. The owner reviews uncertain extractions before they are confirmed.
 */
public final class InvoiceParser {
    private InvoiceParser() {}

    public record Line(String description, BigDecimal qty, BigDecimal unitPrice, BigDecimal amount) {}
    public record Extraction(String vendor, String number, LocalDate invoiceDate, LocalDate dueDate, BigDecimal subtotal, BigDecimal tax, BigDecimal total,
                             String paymentStatus, List<Line> lines, List<String> warnings, String confidence) {}

    private static final String MONEY = "\\$?\\s*([0-9]{1,3}(?:,[0-9]{3})+\\.[0-9]{2}|[0-9]+\\.[0-9]{2})";
    private static final Pattern TOTAL = Pattern.compile("(?im)^(?!.*sub\\s*-?\\s*total).*?\\b(grand\\s+total|total\\s+due|amount\\s+due|balance\\s+due|total\\s+amount|invoice\\s+total|total)\\b[^0-9\\n]{0,20}" + MONEY);
    private static final Pattern SUBTOTAL = Pattern.compile("(?im)\\bsub\\s*-?\\s*total\\b[^0-9\\n]{0,20}" + MONEY);
    private static final Pattern TAX = Pattern.compile("(?im)\\b(?:sales\\s+tax|tax|vat|gst|hst)\\b[^0-9\\n]{0,24}?" + MONEY);
    private static final Pattern NUMBER = Pattern.compile("(?i)\\b(?:invoice|receipt|bill|order|inv)\\s*(?:no\\.?|number|num|#)?\\s*[:#]?\\s*([A-Z0-9][A-Z0-9\\-/]{2,})");
    private static final Pattern LINE4 = Pattern.compile("^(.{2,}?)\\s+(\\d+(?:\\.\\d+)?)\\s*[x@]?\\s+\\$?([0-9,]+\\.\\d{2})\\s+\\$?([0-9,]+\\.\\d{2})$");
    private static final Pattern LINE2 = Pattern.compile("^(.{2,}?)\\s+\\$?([0-9,]+\\.\\d{2})$");
    private static final Pattern DATE_TOKEN = Pattern.compile("(\\d{4}-\\d{2}-\\d{2}|\\d{1,2}[/-]\\d{1,2}[/-]\\d{4}|\\d{1,2} [A-Za-z]{3} \\d{4}|[A-Za-z]{3,9} \\d{1,2}, \\d{4})");
    private static final List<DateTimeFormatter> DATES = List.of(
            DateTimeFormatter.ofPattern("uuuu-MM-dd"), DateTimeFormatter.ofPattern("M/d/uuuu"), DateTimeFormatter.ofPattern("M-d-uuuu"),
            DateTimeFormatter.ofPattern("d MMM uuuu", Locale.ENGLISH), DateTimeFormatter.ofPattern("MMM d, uuuu", Locale.ENGLISH), DateTimeFormatter.ofPattern("MMMM d, uuuu", Locale.ENGLISH));
    private static final Pattern SUMMARY_WORDS = Pattern.compile(".*\\b(total|tax|due|balance|subtotal|tip|change|cash|visa|mastercard|payment|invoice|date|terms|phone|fax|page)\\b.*", Pattern.CASE_INSENSITIVE);

    public static Extraction parse(String text) {
        List<String> lines = Arrays.stream(text.split("\\R")).map(String::trim).filter(s -> !s.isEmpty()).toList();
        List<String> warnings = new ArrayList<>();

        BigDecimal total = null; Matcher m = TOTAL.matcher(text);
        while (m.find()) { BigDecimal v = money(m.group(2)); if (total == null || v.compareTo(total) > 0) total = v; }   // the invoice total is the largest total-labelled amount
        BigDecimal tax = null; m = TAX.matcher(text);
        while (m.find()) { BigDecimal v = money(m.group(1)); if (tax == null || v.compareTo(tax) > 0) tax = v; }
        BigDecimal sub = null; m = SUBTOTAL.matcher(text); if (m.find()) sub = money(m.group(1));

        String vendor = lines.stream().filter(l -> !SUMMARY_WORDS.matcher(l).matches() && !l.matches(".*\\d{3,}.*") && l.length() <= 60 && l.length() >= 2).findFirst().orElse(null);
        String number = null; m = NUMBER.matcher(text);
        while (m.find()) { String c = m.group(1); if (c.chars().anyMatch(Character::isDigit)) { number = c; break; } }
        LocalDate invoiceDate = findDate(lines, true), dueDate = findDate(lines, false);

        List<Line> items = new ArrayList<>();
        for (String l : lines) {
            Matcher a = LINE4.matcher(l), b = LINE2.matcher(l);
            if (a.matches() && !SUMMARY_WORDS.matcher(a.group(1)).matches()) items.add(new Line(a.group(1), new BigDecimal(a.group(2)), money(a.group(3)), money(a.group(4))));
            else if (b.matches() && !SUMMARY_WORDS.matcher(b.group(1)).matches()) items.add(new Line(b.group(1), null, null, money(b.group(2))));
        }

        String status = paymentStatus(text);
        if (vendor == null) warnings.add("Vendor name not found");
        if (number == null) warnings.add("Invoice number not found");
        if (invoiceDate == null) warnings.add("Invoice date not found");
        if (total == null) warnings.add("Total amount not found");
        if (total != null && sub != null && tax != null && sub.add(tax).subtract(total).abs().compareTo(new BigDecimal("0.02")) > 0) warnings.add("Subtotal + tax does not equal the total");
        if (sub != null && !items.isEmpty()) {
            BigDecimal sum = items.stream().map(Line::amount).reduce(BigDecimal.ZERO, BigDecimal::add);
            if (sum.subtract(sub).abs().compareTo(new BigDecimal("0.02")) > 0) warnings.add("Line items add up to " + sum + " but the subtotal is " + sub);
        }
        int core = (vendor != null ? 1 : 0) + (number != null ? 1 : 0) + (invoiceDate != null ? 1 : 0) + (total != null ? 1 : 0);
        return new Extraction(vendor, number, invoiceDate, dueDate, sub, tax, total, status, items, warnings, core == 4 ? "high" : core == 3 ? "medium" : "low");
    }

    private static String paymentStatus(String text) {
        String t = text.toLowerCase(Locale.ROOT);
        if (t.matches("(?s).*\\b(unpaid|past due|overdue|balance due|amount due|payment due)\\b.*")) return t.matches("(?s).*(balance|amount) due[^0-9\\n]{0,15}\\$?\\s*0+\\.00.*") ? "PAID" : "UNPAID";
        if (t.matches("(?s).*\\bpaid\\b.*")) return "PAID";
        return "UNKNOWN";
    }

    /** invoiceDate=true: the date on an invoice/date line (not a due line); false: the date on a due-date line. */
    private static LocalDate findDate(List<String> lines, boolean invoice) {
        List<String> ordered = new ArrayList<>();
        for (String l : lines) {
            String k = l.toLowerCase(Locale.ROOT); boolean due = k.contains("due");
            if (invoice ? (!due && k.matches(".*\\b(date|issued)\\b.*")) : due) ordered.add(l);
        }
        if (invoice) for (String l : lines) if (!l.toLowerCase(Locale.ROOT).contains("due")) ordered.add(l);   // fall back to the first date anywhere
        for (String l : ordered) { Matcher m = DATE_TOKEN.matcher(l); while (m.find()) { LocalDate d = toDate(m.group(1)); if (d != null) return d; } }
        return null;
    }

    private static LocalDate toDate(String s) {
        for (DateTimeFormatter f : DATES) { try { return LocalDate.parse(s, f); } catch (Exception ignore) { /* next format */ } }
        return null;
    }
    private static BigDecimal money(String s) { return new BigDecimal(s.replace(",", "").replace("$", "").trim()); }
}
