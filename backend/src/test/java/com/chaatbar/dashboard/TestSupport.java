package com.chaatbar.dashboard;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.usermodel.CreationHelper;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;

import java.io.ByteArrayOutputStream;
import java.time.LocalDateTime;
import java.util.List;

/** Builds small, fully synthetic fixtures in code: the repository never contains real restaurant data. */
final class TestSupport {
    private TestSupport() {}

    record Order(long gid, LocalDateTime ts, String type, String status, double discount, String voidReason) {}
    record Line(long gid, long order, long item, double qty, double price) {}
    record PayH(long gid, long order, double bill, double tax, double total) {}
    record PayD(long gid, long header, String type, double amount, double change, double tip) {}

    static byte[] workbook(List<Order> orders, List<Line> lines, List<PayH> payH, List<PayD> payD, boolean omitPriceColumn) throws Exception {
        try (XSSFWorkbook wb = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            CreationHelper ch = wb.getCreationHelper(); CellStyle dateStyle = wb.createCellStyle(); dateStyle.setDataFormat(ch.createDataFormat().getFormat("yyyy-mm-dd hh:mm:ss"));
            Sheet items = wb.createSheet("Tblfgitems");
            header(items, omitPriceColumn ? new String[]{"GID", "ButtonText", "Category"} : new String[]{"GID", "ButtonText", "Category", "UnitPrice", "HotItem", "Disabled"});
            Object[][] it = {{1, "Pani Puri", 10, 7.99}, {2, "Vada Pav", 618, 3.99}, {3, "Chai", 628, 2.50}};
            for (int i = 0; i < it.length; i++) { Row r = items.createRow(i + 1); for (int c = 0; c < (omitPriceColumn ? 3 : 4); c++) cell(r, c, it[i][c]); }

            Sheet h = wb.createSheet("TblSaleOrderHeader");
            header(h, new String[]{"GID", "OrderNo", "OrderDate", "OrderType", "OrderStatus", "DiscountAmount", "TaxPercent", "VoidReason", "CustomerGID"});
            for (int i = 0; i < orders.size(); i++) {
                Order o = orders.get(i); Row r = h.createRow(i + 1);
                r.createCell(0).setCellValue(o.gid()); r.createCell(1).setCellValue("ORD-" + o.gid());
                r.createCell(2).setCellValue(o.ts()); r.getCell(2).setCellStyle(dateStyle);
                r.createCell(3).setCellValue(o.type()); r.createCell(4).setCellValue(o.status()); r.createCell(5).setCellValue(o.discount()); r.createCell(6).setCellValue(8.25);
                if (o.voidReason() != null) r.createCell(7).setCellValue(o.voidReason()); r.createCell(8).setCellValue(0);
            }
            Sheet d = wb.createSheet("TblSaleOrderDetail");
            header(d, new String[]{"GID", "OrderGID", "ItemGID", "Qty", "UnitPrice", "CurrentStatus"});
            for (int i = 0; i < lines.size(); i++) { Line l = lines.get(i); Row r = d.createRow(i + 1); cell(r, 0, l.gid()); cell(r, 1, l.order()); cell(r, 2, l.item()); cell(r, 3, l.qty()); cell(r, 4, l.price()); cell(r, 5, "New"); }
            Sheet ph = wb.createSheet("TblSaleOrderPaymentHeader");
            header(ph, new String[]{"GID", "OrderGID", "BillAmount", "TaxAmount", "TotalAmount"});
            for (int i = 0; i < payH.size(); i++) { PayH p = payH.get(i); Row r = ph.createRow(i + 1); cell(r, 0, p.gid()); cell(r, 1, p.order()); cell(r, 2, p.bill()); cell(r, 3, p.tax()); cell(r, 4, p.total()); }
            Sheet pd = wb.createSheet("TblSaleOrderPaymentDetail");
            header(pd, new String[]{"GID", "HeaderGID", "PaymentType", "Amount", "ChangeAmount", "TipAmount"});
            for (int i = 0; i < payD.size(); i++) { PayD p = payD.get(i); Row r = pd.createRow(i + 1); cell(r, 0, p.gid()); cell(r, 1, p.header()); cell(r, 2, p.type()); cell(r, 3, p.amount()); cell(r, 4, p.change()); cell(r, 5, p.tip()); }
            wb.write(out); return out.toByteArray();
        }
    }

    private static void header(Sheet s, String[] names) { Row r = s.createRow(0); for (int i = 0; i < names.length; i++) r.createCell(i).setCellValue(names[i]); }
    private static void cell(Row r, int c, Object v) { if (v instanceof Number n) r.createCell(c).setCellValue(n.doubleValue()); else r.createCell(c).setCellValue(String.valueOf(v)); }

    /** Baseline: 2 paid orders (cash and card), 1 cancelled, 1 open ticket. Gross 54.13, card 32.48, cash 21.65, tip 5. */
    static byte[] baseline() throws Exception {
        return workbook(
                List.of(new Order(1, LocalDateTime.of(2026, 3, 2, 12, 30), "Fast Sale", "Paid", 0, null), new Order(2, LocalDateTime.of(2026, 3, 2, 19, 10), "OpenTable", "Paid", 1, null),
                        new Order(3, LocalDateTime.of(2026, 3, 3, 13, 0), "CarryOut", "Cancelled", 0, "Mistake"), new Order(4, LocalDateTime.of(2026, 3, 3, 14, 0), "Fast Sale", "New", 0, null)),
                List.of(new Line(11, 1, 1, 2, 7.99), new Line(12, 1, 2, 1, 3.99), new Line(13, 2, 1, 1, 7.99), new Line(14, 2, 3, 3, 2.50), new Line(15, 3, 1, 1, 7.99)),
                List.of(new PayH(21, 1, 20.00, 1.65, 21.65), new PayH(22, 2, 30.00, 2.48, 32.48)),
                List.of(new PayD(31, 21, "Cash", 25.00, 3.35, 0), new PayD(32, 22, "CreditCard", 32.48, 0, 5.00)), false);
    }

    /** Same orders re-exported later: order 1's payment total changed, and a new paid order 5 appeared. */
    static byte[] updated() throws Exception {
        return workbook(
                List.of(new Order(1, LocalDateTime.of(2026, 3, 2, 12, 30), "Fast Sale", "Paid", 0, null), new Order(2, LocalDateTime.of(2026, 3, 2, 19, 10), "OpenTable", "Paid", 1, null),
                        new Order(3, LocalDateTime.of(2026, 3, 3, 13, 0), "CarryOut", "Cancelled", 0, "Mistake"), new Order(4, LocalDateTime.of(2026, 3, 3, 14, 0), "Fast Sale", "New", 0, null),
                        new Order(5, LocalDateTime.of(2026, 3, 4, 18, 0), "Fast Sale", "Paid", 0, null)),
                List.of(new Line(11, 1, 1, 2, 7.99), new Line(12, 1, 2, 1, 3.99), new Line(13, 2, 1, 1, 7.99), new Line(14, 2, 3, 3, 2.50), new Line(15, 3, 1, 1, 7.99), new Line(16, 5, 2, 2, 3.99)),
                List.of(new PayH(21, 1, 20.00, 1.65, 22.65), new PayH(22, 2, 30.00, 2.48, 32.48), new PayH(23, 5, 7.98, 0.66, 8.64)),
                List.of(new PayD(31, 21, "Cash", 25.00, 2.35, 0), new PayD(32, 22, "CreditCard", 32.48, 0, 5.00), new PayD(33, 23, "CreditCard", 8.64, 0, 0)), false);
    }

    static byte[] pdf(String... lines) throws Exception {
        try (PDDocument doc = new PDDocument(); var out = new ByteArrayOutputStream()) {
            PDPage page = new PDPage(); doc.addPage(page);
            try (var cs = new PDPageContentStream(doc, page)) {
                cs.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 11); cs.beginText(); cs.setLeading(15); cs.newLineAtOffset(50, 720);
                for (String l : lines) { cs.showText(l); cs.newLine(); }
                cs.endText();
            }
            doc.save(out); return out.toByteArray();
        }
    }

    static byte[] invoicePdf(String number) throws Exception {
        return pdf("Sharma Wholesale Foods", "Invoice No: " + number, "Date: 2026-11-25", "Due Date: 2026-12-10", "Paneer 10 kg 2 x 12.50 25.00", "Potatoes 50 lb 1 x 40.00 40.00",
                "Subtotal $65.00", "Sales Tax $5.36", "Total Due $70.36");
    }
}
