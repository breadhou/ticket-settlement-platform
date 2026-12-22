package com.ticket.common.core.money;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.*;

class MoneyUtilsTest {

    @Test
    void shouldCalculateAndFormatFenAccurately() {
        assertEquals(76_000L, MoneyUtils.multiply(38_000L, 2));
        assertEquals(166_000L, MoneyUtils.add(38_000L, 128_000L));
        assertEquals(90_000L, MoneyUtils.subtract(128_000L, 38_000L));

        assertEquals("380.00", MoneyUtils.fenToYuanString(38_000L));
        assertEquals("1.05", MoneyUtils.fenToYuanString(105L));
        assertEquals("0.00", MoneyUtils.fenToYuanString(0L));
        assertEquals("-0.50", MoneyUtils.fenToYuanString(-50L));

        assertEquals(38_000L, MoneyUtils.yuanToFen("380"));
        assertEquals(38_050L, MoneyUtils.yuanToFen("380.50"));
        assertEquals(128_000L, MoneyUtils.yuanToFen(new BigDecimal("1280.00")));
    }

    @Test
    void shouldRejectPrecisionLossNegativeQuantityAndOverflow() {
        assertThrows(IllegalArgumentException.class, () -> MoneyUtils.yuanToFen("12.345"));
        assertThrows(IllegalArgumentException.class, () -> MoneyUtils.multiply(38_000L, -1));
        assertThrows(IllegalArgumentException.class, () -> MoneyUtils.assertPositive(0L, "amountFen"));
        assertThrows(IllegalArgumentException.class, () -> MoneyUtils.assertNonNegative(-1L, "amountFen"));
        assertThrows(ArithmeticException.class, () -> MoneyUtils.add(Long.MAX_VALUE, 1L));
    }
}
