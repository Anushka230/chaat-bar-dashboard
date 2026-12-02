package com.chaatbar.dashboard;

import com.chaatbar.dashboard.invoice.InvoiceParser;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;

import static org.junit.jupiter.api.Assertions.*;

class InvoiceParserTest {
    @Test
    void readsAFullInvoice() {
        var x = InvoiceParser.parse("Sharma Wholesale Foods\nInvoice No: INV-20458\nDate: 11/25/2026\nDue Date: Dec 10, 2026\nPaneer 10 kg 2 x 12.50 25.00\nPotatoes 50 lb 1 x 40.00 40.00\nSubtotal $65.00\nSales Tax $5.36\nTotal Due $70.36\n");
        assertEquals("Sharma Wholesale Foods", x.vendor());
        assertEquals("INV-20458", x.number());
        assertEquals(LocalDate.of(2026, 11, 25), x.invoiceDate());
        assertEquals(LocalDate.of(2026, 12, 10), x.dueDate());
        assertEquals(new BigDecimal("70.36"), x.total());
        assertEquals(new BigDecimal("5.36"), x.tax());
        assertEquals(new BigDecimal("65.00"), x.subtotal());
        assertEquals(2, x.lines().size());
        assertEquals("high", x.confidence());
        assertTrue(x.warnings().isEmpty(), x.warnings().toString());
    }

    @Test
    void missingFieldsStayNullAndAreFlaggedNeverInvented() {
        var x = InvoiceParser.parse("Scribbled receipt\nthanks for visiting\n");
        assertNull(x.total()); assertNull(x.number()); assertNull(x.invoiceDate());
        assertEquals("low", x.confidence());
        assertTrue(x.warnings().contains("Total amount not found"));
        assertTrue(x.warnings().contains("Invoice date not found"));
    }

    @Test
    void inconsistentTotalsAreFlagged() {
        var x = InvoiceParser.parse("Acme Supplies\nInvoice # A-100\nDate: 2026-01-05\nSubtotal $100.00\nTax $8.00\nTotal $150.00\n");
        assertTrue(x.warnings().stream().anyMatch(w -> w.contains("does not equal the total")));
    }

    @Test
    void paidAndUnpaidAreDetected() {
        assertEquals("PAID", InvoiceParser.parse("Acme\nInvoice # A-1\nDate: 2026-01-05\nTotal $10.00\nPAID\n").paymentStatus());
        assertEquals("UNPAID", InvoiceParser.parse("Acme\nInvoice # A-1\nDate: 2026-01-05\nTotal $10.00\nBalance due $10.00\n").paymentStatus());
        assertEquals("UNKNOWN", InvoiceParser.parse("Acme\nInvoice # A-1\nDate: 2026-01-05\nTotal $10.00\n").paymentStatus());
    }
}
