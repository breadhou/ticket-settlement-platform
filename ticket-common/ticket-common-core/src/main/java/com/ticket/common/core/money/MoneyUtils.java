package com.ticket.common.core.money;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * Exact monetary arithmetic utility strictly based on integer fen (CNY cents, long).
 * Never uses floating-point types.
 */
public final class MoneyUtils {

    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100L);

    private MoneyUtils() {
    }

    public static long add(long fenA, long fenB) {
        return Math.addExact(fenA, fenB);
    }

    public static long subtract(long fenA, long fenB) {
        return Math.subtractExact(fenA, fenB);
    }

    public static long multiply(long unitPriceFen, int quantity) {
        if (quantity < 0) {
            throw new IllegalArgumentException("quantity must be non-negative: " + quantity);
        }
        return Math.multiplyExact(unitPriceFen, (long) quantity);
    }

    public static void assertPositive(long amountFen, String fieldName) {
        if (amountFen <= 0) {
            throw new IllegalArgumentException(fieldName + " must be > 0 fen, got: " + amountFen);
        }
    }

    public static void assertNonNegative(long amountFen, String fieldName) {
        if (amountFen < 0) {
            throw new IllegalArgumentException(fieldName + " must be >= 0 fen, got: " + amountFen);
        }
    }

    /**
     * Converts yuan string (at most 2 decimal places) into exact fen.
     */
    public static long yuanToFen(String yuanText) {
        if (yuanText == null || yuanText.isBlank()) {
            throw new IllegalArgumentException("yuanText must not be blank");
        }
        BigDecimal yuan = new BigDecimal(yuanText.trim());
        BigDecimal fenDecimal = yuan.multiply(HUNDRED);
        if (fenDecimal.stripTrailingZeros().scale() > 0) {
            throw new IllegalArgumentException("Amount has more than 2 decimal places: " + yuanText);
        }
        return fenDecimal.longValueExact();
    }

    public static long yuanToFen(BigDecimal yuan) {
        if (yuan == null) {
            throw new IllegalArgumentException("yuan must not be null");
        }
        return yuan.multiply(HUNDRED).setScale(0, RoundingMode.UNNECESSARY).longValueExact();
    }

    /**
     * Formats fen into standard yuan string with 2 decimal places (e.g., 38000 -> "380.00", -50 -> "-0.50").
     */
    public static String fenToYuanString(long fen) {
        boolean negative = fen < 0;
        BigDecimal absFen = BigDecimal.valueOf(fen).abs();
        String formatted = absFen.divide(HUNDRED, 2, RoundingMode.UNNECESSARY).toPlainString();
        return negative ? "-" + formatted : formatted;
    }
}
