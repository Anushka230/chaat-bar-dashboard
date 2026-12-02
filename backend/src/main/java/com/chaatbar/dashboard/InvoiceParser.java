package com.chaatbar.dashboard;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;

import java.io.IOException;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Heuristic extraction of vendor, number, date, tax, total and line items from the text layer of an invoice / receipt PDF.
 * Scanned (image-only) PDFs have no text layer and are rejected with a clear message: they need OCR.
 */
public final class InvoiceParser {
    private InvoiceParser() {}

    private static final String MONEY = "\\$?\\s*([0-9]{1,3}(?:,[0-9]{3})*\\.[0-9]{2}|[0-9]+\\.[0-9]{2})";
    private static final Pattern TOTAL = Pattern.compile("(?im)^(?!.*sub\\s*-?\\s*total).*?\\b(grand\\s+total|total\\s+due|amount\\s+due|balance\\s+due|total\\s+amount|total)\\b[^0-9\\n]{0,20}" + MONEY);
    private static final Pattern SUBTOTAL = Pattern.compile("(?im)\\bsub\\s*-?\\s*total\\b[^0-9\\n]{0,20}" + MONEY);
    private static final Pattern TAX = Pattern.compile("(?im)\\b(?:sales\\s+tax|tax|vat|gst|hst)\\b[^0-9\\n]{0,24}?" + MONEY);
    private static final Pattern NUMBER = Pattern.compile("(?i)\\b(?:invoice|receipt|bill|order|inv)\\s*(?:no\\.?|number|num|#)?\\s*[:#]?\\s*([A-Z0-9][A-Z0-9\\-/]{2,})");
    private static final Pattern LINE4 = Pattern.compile("^(.{2,}?)\\s+(\\d+(?:\\.\\d+)?)\\s*[x@]?\\s+\\$?[0-9,]+\\.\\d{2}\\s+\\$?([0-9,]+\\.\\d{2})$");
    private static final Pattern LINE2 = Pattern.compile("^(.{2,}?)\\s+\\$?([0-9,]+\\.\\d{2})$");
    private static final List<DateTimeFormatter> DATES = List.of(
            DateTimeFormatter.ofPattern("uuuu-MM-dd"), DateTimeFormatter.ofPattern("M/d/uuuu"), DateTimeFormatter.ofPattern("M-d-uuuu"),
            DateTimeFormatter.ofPattern("d MMM uuuu", Locale.ENGLISH), DateTimeFormatter.ofPattern("MMM d, uuuu", Locale.ENGLISH), DateTimeFormatter.ofPattern("MMMM d, uuuu", Locale.ENGLISH));
    private static final Pattern DATE_TOKEN = Pattern.compile("(\\d{4}-\\d{2}-\\d{2}|\\d{1,2}[/-]\\d{1,2}[/-]\\d{4}|\\d{1,2} [A-Za-z]{3} \\d{4}|[A-Za-z]{3,9} \\d{1,2}, \\d{4})");

    public static String text(byte[] pdf) throws IOException {
        try (PDDocument d = Loader.loadPDF(pdf)) { return new PDFTextStripper().getText(d); }
    }

    public static Doc parse(String id, String filename, String uploadedAt, byte[] pdf) throws IOException {
        String text = text(pdf);
        if (text.isBlank()) throw new IllegalArgumentException("This PDF has no text layer (it looks scanned). Upload a text-based PDF or an OCR'd copy.");
        return fromText(id, filename, uploadedAt, text);
    }

    static Doc fromText(String id, String filename, String uploadedAt, String text) {
        List<String> lines = Arrays.stream(text.split("\\R")).map(String::trim).filter(s -> !s.isEmpty()).toList();
        double total = 0; Matcher m = TOTAL.matcher(text);
        while (m.find()) total = Math.max(total, money(m.group(2)));   // the invoice total is the largest total-labelled amount
        if (total <= 0) throw new IllegalArgumentException("Could not find a total amount in this PDF.");
        double tax = 0; m = TAX.matcher(text); while (m.find()) tax = Math.max(tax, money(m.group(1)));
        double sub = 0; m = SUBTOTAL.matcher(text); if (m.find()) sub = money(m.group(1));
        if (sub == 0 && tax > 0 && total > tax) sub = Math.round((total - tax) * 100) / 100.0;

        String vendor = lines.stream()
                .filter(l -> !l.matches("(?i).*\\b(invoice|receipt|bill to|statement|page \\d+)\\b.*") && !l.matches(".*\\d{3,}.*") && l.length() <= 60)
                .findFirst().orElse("Unknown vendor");
        String number = ""; m = NUMBER.matcher(text);
        while (m.find()) { String c = m.group(1); if (c.chars().anyMatch(Character::isDigit)) { number = c; break; } }
        String date = findDate(lines);

        List<Doc.Line> items = new ArrayList<>();
        for (String l : lines) {
            Matcher a = LINE4.matcher(l), b = LINE2.matcher(l);
            if (a.matches() && !isSummary(a.group(1))) items.add(new Doc.Line(a.group(1), Double.parseDouble(a.group(2)), money(a.group(3))));
            else if (b.matches() && !isSummary(b.group(1))) items.add(new Doc.Line(b.group(1), 1, money(b.group(2))));
        }
        int found = (vendor.equals("Unknown vendor") ? 0 : 1) + (date.isEmpty() ? 0 : 1) + (number.isEmpty() ? 0 : 1);
        String conf = found >= 3 ? "high" : found == 2 ? "medium" : "low";
        String preview = text.length() > 700 ? text.substring(0, 700) : text;
        return new Doc(id, filename, uploadedAt, vendor, number, date, sub, tax, total, conf, items, preview.trim());
    }

    private static boolean isSummary(String d) {
        String k = d.toLowerCase(Locale.ROOT).replaceAll("[^a-z ]", "").trim();
        return k.isEmpty() || k.matches(".*\\b(total|tax|due|balance|subtotal|tip|change|cash|visa|mastercard|payment)\\b.*");
    }

    private static String findDate(List<String> lines) {
        // prefer a date on a line labelled date/issued, otherwise the first date in the document
        List<String> ordered = new ArrayList<>(lines.stream().filter(l -> l.toLowerCase(Locale.ROOT).matches(".*\\b(date|issued)\\b.*")).toList());
        ordered.addAll(lines);
        for (String l : ordered) { Matcher m = DATE_TOKEN.matcher(l); while (m.find()) { String iso = toIso(m.group(1)); if (iso != null) return iso; } }
        return "";
    }

    private static String toIso(String s) {
        for (DateTimeFormatter f : DATES) { try { return LocalDate.parse(s, f).toString(); } catch (Exception ignore) { /* next format */ } }
        return null;
    }

    private static double money(String s) { return Double.parseDouble(s.replace(",", "").replace("$", "").trim()); }
}
