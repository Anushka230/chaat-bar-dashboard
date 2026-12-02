package com.chaatbar.dashboard;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Locale;

/**
 * Vendor-neutral order as pushed by a POS (webhook) or read from a drop-folder .json file.
 * externalId makes ingestion idempotent: re-sending the same order replaces it, never double counts.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record PosOrder(String externalId, String timestamp, String channel, String status,
                       double subtotal, double tax, double total, double tip, double discount,
                       List<Pay> payments, List<Line> lines) {

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Pay(String method, double amount) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Line(String name, String category, double qty, double unitPrice, boolean voided) {}

    static volatile ZoneId ZONE = ZoneId.of("America/Chicago");

    /** @return null when the order is valid, otherwise a human readable reason */
    public String problem() {
        if (externalId == null || externalId.isBlank()) return "externalId is required";
        if (parseTime() == null) return "timestamp must be ISO-8601 (e.g. 2026-12-02T18:45:00)";
        if (total < 0 || tax < 0 || subtotal < 0 || tip < 0) return "amounts must not be negative";
        if (normStatus() == null) return "status must be Paid, Cancelled or New";
        return null;
    }

    LocalDateTime parseTime() {
        if (timestamp == null) return null;
        try { return OffsetDateTime.parse(timestamp).atZoneSameInstant(ZONE).toLocalDateTime(); } catch (Exception ignore) { /* try local time */ }
        try { return LocalDateTime.parse(timestamp); } catch (Exception e) { return null; }
    }

    String normStatus() {
        String s = status == null || status.isBlank() ? "paid" : status.trim().toLowerCase(Locale.ROOT);
        return switch (s) {
            case "paid", "completed", "closed" -> "Paid";
            case "cancelled", "canceled", "void", "voided" -> "Cancelled";
            case "new", "open" -> "New";
            default -> null;
        };
    }

    private String normChannel() {
        String c = channel == null ? "" : channel.toLowerCase(Locale.ROOT);
        if (c.contains("dine") || c.contains("table")) return "Dine-in";
        if (c.contains("carry") || c.contains("take") || c.contains("pick") || c.contains("delivery")) return "Carry-out";
        return "Counter";
    }

    DatasetBuilder.Order toOrder() {
        LocalDateTime dt = parseTime(); String st = normStatus();
        if (dt == null || st == null) return null;
        var o = new DatasetBuilder.Order();
        o.date = dt.toLocalDate().toString(); o.hour = dt.getHour(); o.type = normChannel(); o.status = st; o.voidReason = "";
        o.discount = discount; o.tip = tip; o.tax = tax; o.total = total > 0 ? total : subtotal + tax;
        o.bill = subtotal > 0 ? subtotal : Math.max(0, o.total - tax);
        if (payments != null) for (Pay p : payments) {
            String m = p.method() == null ? "" : p.method().toLowerCase(Locale.ROOT);
            if (m.contains("cash")) o.cash += p.amount();
            else if (m.contains("card") || m.contains("credit") || m.contains("debit")) o.card += p.amount();
            else o.other += p.amount();
        }
        return o;
    }
}
