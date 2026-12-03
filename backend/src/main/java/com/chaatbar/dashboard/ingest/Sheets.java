package com.chaatbar.dashboard.ingest;

import org.apache.poi.hssf.usermodel.HSSFWorkbook;
import org.apache.poi.openxml4j.opc.OPCPackage;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.xssf.eventusermodel.ReadOnlySharedStringsTable;
import org.apache.poi.xssf.eventusermodel.XSSFReader;
import org.xml.sax.Attributes;
import org.xml.sax.InputSource;
import org.xml.sax.helpers.DefaultHandler;

import javax.xml.parsers.SAXParserFactory;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.*;

/**
 * Fast spreadsheet scanning. .xlsx files are read with a SAX parser straight from the sheet XML and only the columns that were
 * asked for are kept (the POS export has ~2 million cells, most of them unused), which is several times faster than building a
 * cell object model. .xls files (small, legacy) go through POI's HSSF model.
 */
final class Sheets {
    private Sheets() {}

    /** One data row: look values up by column name. */
    static final class Rec {
        private final Map<String, Integer> cols; private final Object[] cells; final int rowNum;
        Rec(Map<String, Integer> cols, Object[] cells, int rowNum) { this.cols = cols; this.cells = cells; this.rowNum = rowNum; }
        private Object v(String n) { Integer i = cols.get(n); return i == null || i >= cells.length ? null : cells[i]; }
        double d(String n) {
            Object o = v(n);
            if (o instanceof Double x) return x;
            if (o instanceof String s) { try { return Double.parseDouble(s.trim()); } catch (NumberFormatException e) { return 0; } }
            return 0;
        }
        long l(String n) { return (long) d(n); }
        BigDecimal m(String n) { double v = d(n); if (Double.isNaN(v) || Double.isInfinite(v)) throw new IllegalArgumentException(n + " is not a number"); return BigDecimal.valueOf(v).setScale(3, java.math.RoundingMode.HALF_UP); }
        String s(String n) {
            Object o = v(n); String t;
            if (o instanceof String x) t = x.trim(); else if (o instanceof Double x) t = BigDecimal.valueOf(x).stripTrailingZeros().toPlainString(); else t = "";
            return t.equals("NULL") ? "" : t;
        }
        String name(String n, String fallback) { String v = s(n); return v.isEmpty() ? fallback : v; }
        LocalDateTime dt(String n) {
            Object o = v(n);
            if (o instanceof Double x) {
                // Excel serial (days since 1899-12-30). Rounded to the nearest millisecond: that removes binary floating-point error
                // without moving a 19:59:59.997 order into the next hour (the POS stores sub-second times).
                if (x < 1 || x > 2_958_465) return null;
                return LocalDateTime.of(1899, 12, 30, 0, 0).plusNanos(Math.round(x * 86_400_000.0) * 1_000_000L);
            }
            if (o instanceof String x) { try { return LocalDateTime.parse(x.trim().replace(' ', 'T')); } catch (Exception e) { return null; } }
            return null;
        }
    }

    interface Listener {
        /** Called once per wanted sheet with its header; throw to reject the sheet. */
        void header(String sheetKey, Map<String, Integer> cols);
        void row(String sheetKey, Rec rec);
    }

    /** @param wanted sheet key (matched case-insensitively against the sheet name) -> the column names to keep */
    static void scan(byte[] bytes, String filename, Map<String, Set<String>> wanted, Listener l) throws Exception {
        if (filename.toLowerCase(Locale.ROOT).endsWith(".xls")) scanXls(bytes, wanted, l); else scanXlsx(bytes, wanted, l);
    }

    /** Sheet names only (cheap: nothing is parsed). Empty for the legacy .xls format. */
    static List<String> sheetNames(byte[] bytes, String filename) throws Exception {
        List<String> names = new ArrayList<>();
        if (filename.toLowerCase(Locale.ROOT).endsWith(".xls")) return names;
        try (OPCPackage pkg = OPCPackage.open(new ByteArrayInputStream(bytes))) {
            XSSFReader.SheetIterator it = (XSSFReader.SheetIterator) new XSSFReader(pkg).getSheetsData();
            while (it.hasNext()) { try (InputStream in = it.next()) { names.add(it.getSheetName()); } }
        }
        return names;
    }

    private static String match(Map<String, Set<String>> wanted, String sheetName) {
        for (String k : wanted.keySet()) if (k.equalsIgnoreCase(sheetName.trim())) return k;
        return null;
    }

    // ------------------------------------------------------------------ .xlsx (SAX)
    private static void scanXlsx(byte[] bytes, Map<String, Set<String>> wanted, Listener l) throws Exception {
        try (OPCPackage pkg = OPCPackage.open(new ByteArrayInputStream(bytes))) {
            XSSFReader reader = new XSSFReader(pkg);
            ReadOnlySharedStringsTable sst = new ReadOnlySharedStringsTable(pkg);
            SAXParserFactory f = SAXParserFactory.newInstance(); f.setNamespaceAware(true);
            f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);          // no DTDs / external entities in uploaded files
            f.setFeature("http://xml.org/sax/features/external-general-entities", false);
            XSSFReader.SheetIterator it = (XSSFReader.SheetIterator) reader.getSheetsData();
            while (it.hasNext()) {
                try (InputStream in = it.next()) {
                    String key = match(wanted, it.getSheetName());
                    if (key == null) continue;
                    f.newSAXParser().parse(new InputSource(in), new SheetHandler(key, wanted.get(key), sst, l));
                }
            }
        }
    }

    private static final class SheetHandler extends DefaultHandler {
        private final String key; private final Set<String> wantedNames; private final ReadOnlySharedStringsTable sst; private final Listener l;
        private Map<String, Integer> cols; private boolean[] keep; private Object[] cells; private int rowNum, col, maxCol; private String type; private final StringBuilder text = new StringBuilder(); private boolean capture;
        private final Map<Integer, String> headerNames = new HashMap<>();

        SheetHandler(String key, Set<String> wantedNames, ReadOnlySharedStringsTable sst, Listener l) { this.key = key; this.wantedNames = wantedNames; this.sst = sst; this.l = l; }

        @Override public void startElement(String uri, String local, String qName, Attributes a) {
            switch (local) {
                case "row" -> { rowNum = Integer.parseInt(a.getValue("r")); cells = cols == null ? null : new Object[maxCol + 1]; }
                case "c" -> { col = colIndex(a.getValue("r")); type = a.getValue("t"); text.setLength(0); }
                case "v", "t" -> { capture = true; text.setLength(0); }
                default -> { }
            }
        }
        @Override public void characters(char[] ch, int s, int len) { if (capture) text.append(ch, s, len); }
        @Override public void endElement(String uri, String local, String qName) {
            switch (local) {
                case "v", "t" -> capture = false;
                case "c" -> {
                    if (cols == null) { Object val = value(); if (val instanceof String s) headerNames.put(col, s.trim()); }   // header row: every cell is a name
                    else if (col < keep.length && keep[col]) cells[col] = value();
                }
                case "row" -> {
                    if (cols == null) {
                        cols = new HashMap<>(); for (var e : headerNames.entrySet()) cols.put(e.getValue(), e.getKey());
                        maxCol = headerNames.keySet().stream().max(Integer::compare).orElse(0); keep = new boolean[maxCol + 1];
                        for (String n : wantedNames) { Integer i = cols.get(n); if (i != null) keep[i] = true; }
                        l.header(key, cols);
                    } else if (cells != null) l.row(key, new Rec(cols, cells, rowNum));
                }
                default -> { }
            }
        }
        private Object value() {
            String t = text.toString();
            if (t.isEmpty()) return null;
            try {
                if ("s".equals(type)) return sst.getItemAt(Integer.parseInt(t.trim())).getString();
                if ("str".equals(type) || "inlineStr".equals(type)) return t;
                if ("b".equals(type)) return "1".equals(t.trim()) ? 1.0 : 0.0;
                if ("e".equals(type)) return null;
                return Double.parseDouble(t.trim());
            } catch (RuntimeException e) { return t; }
        }
        private static int colIndex(String ref) { int n = 0; for (int i = 0; i < ref.length(); i++) { char c = ref.charAt(i); if (c < 'A') break; n = n * 26 + (c - 'A' + 1); } return n - 1; }
    }

    // ------------------------------------------------------------------ .xls (HSSF)
    private static void scanXls(byte[] bytes, Map<String, Set<String>> wanted, Listener l) throws Exception {
        try (Workbook wb = new HSSFWorkbook(new ByteArrayInputStream(bytes))) {
            for (int i = 0; i < wb.getNumberOfSheets(); i++) {
                String key = match(wanted, wb.getSheetName(i)); if (key == null) continue;
                Sheet sh = wb.getSheetAt(i); Map<String, Integer> cols = null; int max = 0;
                for (Row row : sh) {
                    if (cols == null) {
                        cols = new HashMap<>(); for (Cell c : row) if (c.getCellType() == CellType.STRING) { cols.put(c.getStringCellValue().trim(), c.getColumnIndex()); max = Math.max(max, c.getColumnIndex()); }
                        l.header(key, cols); continue;
                    }
                    Object[] cells = new Object[max + 1];
                    for (Cell c : row) {
                        int ci = c.getColumnIndex(); if (ci > max) continue;
                        cells[ci] = switch (c.getCellType()) { case NUMERIC -> c.getNumericCellValue(); case STRING -> c.getStringCellValue(); case BOOLEAN -> c.getBooleanCellValue() ? 1.0 : 0.0; default -> null; };
                    }
                    l.row(key, new Rec(cols, cells, row.getRowNum() + 1));
                }
            }
        }
    }
}
