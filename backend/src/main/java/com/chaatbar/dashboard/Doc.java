package com.chaatbar.dashboard;

import java.util.List;

/** An invoice / receipt extracted from an uploaded PDF. Kept as an expense ledger; never mixed into sales revenue. */
public record Doc(String id, String filename, String uploadedAt, String vendor, String number, String date,
                  double subtotal, double tax, double total, String confidence, List<Line> lines, String preview) {
    public record Line(String desc, double qty, double amount) {}
}
