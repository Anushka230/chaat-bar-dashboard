package com.chaatbar.dashboard.pos;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Locale;

/**
 * Vendor-neutral order, as pushed by a POS webhook, read from a drop-folder .json file, or produced by a {@link PosConnector}.
 * externalId makes ingestion idempotent: re-sending the same order never creates a second one.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record PosOrder(String externalId, String timestamp, String channel, String status,
                       BigDecimal subtotal, BigDecimal tax, BigDecimal total, BigDecimal tip, BigDecimal discount,
                       List<Pay> payments, List<Line> lines) {

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Pay(String method, BigDecimal amount) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Line(String name, String category, BigDecimal qty, BigDecimal unitPrice, boolean voided) {}

    private static BigDecimal z(BigDecimal v) { return v == null ? BigDecimal.ZERO : v; }
    public BigDecimal subtotalOrZero() { return z(subtotal); }
    public BigDecimal taxOrZero() { return z(tax); }
    public BigDecimal tipOrZero() { return z(tip); }
    public BigDecimal discountOrZero() { return z(discount); }
    /** Total charged: the supplied total, otherwise subtotal + tax. */
    public BigDecimal totalCharged() { return z(total).signum() > 0 ? total : z(subtotal).add(z(tax)); }
    /** Pre-tax bill: the supplied subtotal, otherwise total - tax. */
    public BigDecimal bill() { return z(subtotal).signum() > 0 ? subtotal : totalCharged().subtract(z(tax)).max(BigDecimal.ZERO); }

    /** @return null when the order is valid, otherwise a human readable reason */
    public String problem(ZoneId zone) {
        if (externalId == null || externalId.isBlank()) return "externalId is required";
        if (externalId.length() > 64) return "externalId is longer than 64 characters";
        if (parseTime(zone) == null) return "timestamp must be ISO-8601 (e.g. 2026-12-02T18:45:00)";
        if (z(total).signum() < 0 || z(tax).signum() < 0 || z(subtotal).signum() < 0 || z(tip).signum() < 0 || z(discount).signum() < 0) return "amounts must not be negative";
        if (normStatus() == null) return "status must be Paid, Cancelled or New";
        if (payments != null) for (Pay p : payments) if (p == null || p.amount() == null || p.amount().signum() < 0) return "every payment needs a non-negative amount";
        if (lines != null) for (Line l : lines) if (l == null || l.unitPrice() == null || l.unitPrice().signum() < 0 || (l.qty() != null && l.qty().signum() < 0)) return "every line needs a non-negative unitPrice and qty";
        return null;
    }

    public LocalDateTime parseTime(ZoneId zone) {
        if (timestamp == null) return null;
        try { return OffsetDateTime.parse(timestamp).atZoneSameInstant(zone).toLocalDateTime(); } catch (Exception ignore) { /* try local time */ }
        try { return LocalDateTime.parse(timestamp); } catch (Exception e) { return null; }
    }

    public String normStatus() {
        String s = status == null || status.isBlank() ? "paid" : status.trim().toLowerCase(Locale.ROOT);
        return switch (s) {
            case "paid", "completed", "closed" -> "Paid";
            case "cancelled", "canceled", "void", "voided" -> "Cancelled";
            case "new", "open" -> "New";
            default -> null;
        };
    }

    public String normChannel() {
        String c = channel == null ? "" : channel.toLowerCase(Locale.ROOT);
        if (c.contains("dine") || c.contains("table")) return "Dine-in";
        if (c.contains("carry") || c.contains("take") || c.contains("pick") || c.contains("delivery")) return "Carry-out";
        return "Counter";
    }

    public static String methodGroup(String method) {
        String m = method == null ? "" : method.toLowerCase(Locale.ROOT);
        if (m.contains("cash")) return "cash";
        if (m.contains("card") || m.contains("credit") || m.contains("debit")) return "card";
        return "other";
    }
}
