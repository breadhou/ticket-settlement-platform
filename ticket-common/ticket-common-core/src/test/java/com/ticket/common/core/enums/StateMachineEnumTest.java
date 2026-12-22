package com.ticket.common.core.enums;

import com.ticket.common.core.exception.BizException;
import com.ticket.common.core.exception.ErrorCode;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class StateMachineEnumTest {

    @Test
    void orderStatusShouldAllowValidTransitionsAndBlockResurrection() {
        // Legal transitions from UNPAID
        assertTrue(OrderStatus.UNPAID.canTransitionTo(OrderStatus.PAID));
        assertTrue(OrderStatus.UNPAID.canTransitionTo(OrderStatus.CANCELLED));
        assertTrue(OrderStatus.UNPAID.canTransitionTo(OrderStatus.CLOSED));
        assertFalse(OrderStatus.UNPAID.canTransitionTo(OrderStatus.ISSUED));
        assertFalse(OrderStatus.UNPAID.canTransitionTo(OrderStatus.REFUNDED));

        // Legal transitions from PAID
        assertTrue(OrderStatus.PAID.canTransitionTo(OrderStatus.ISSUED));
        assertTrue(OrderStatus.PAID.canTransitionTo(OrderStatus.REFUND_PENDING));
        assertFalse(OrderStatus.PAID.canTransitionTo(OrderStatus.CLOSED));

        // CRITICAL: Late payment conflict after CLOSED or CANCELLED
        assertFalse(OrderStatus.CLOSED.canTransitionTo(OrderStatus.PAID),
                "CLOSED order MUST NEVER be resurrected to PAID");
        assertFalse(OrderStatus.CLOSED.canTransitionTo(OrderStatus.ISSUED),
                "CLOSED order MUST NEVER be resurrected to ISSUED");
        assertFalse(OrderStatus.CANCELLED.canTransitionTo(OrderStatus.PAID),
                "CANCELLED order MUST NEVER be resurrected to PAID");
        assertFalse(OrderStatus.CANCELLED.canTransitionTo(OrderStatus.ISSUED),
                "CANCELLED order MUST NEVER be resurrected to ISSUED");
        assertTrue(OrderStatus.CLOSED.canTransitionTo(OrderStatus.REFUND_PENDING),
                "CLOSED order receiving delayed payment MUST transition to REFUND_PENDING");
        assertTrue(OrderStatus.CANCELLED.canTransitionTo(OrderStatus.REFUND_PENDING),
                "CANCELLED order receiving delayed payment MUST transition to REFUND_PENDING");
        assertTrue(OrderStatus.CLOSED.canTransitionTo(OrderStatus.REFUNDED),
                "CLOSED order receiving TOPIC_REFUND_SUCCESS from unilateral reversal/reconcile MUST allow direct REFUNDED");
        assertTrue(OrderStatus.CANCELLED.canTransitionTo(OrderStatus.REFUNDED),
                "CANCELLED order receiving TOPIC_REFUND_SUCCESS from unilateral reversal/reconcile MUST allow direct REFUNDED");

        // Assert exception thrown on illegal resurrection
        BizException ex = assertThrows(BizException.class,
                () -> OrderStatus.CLOSED.assertCanTransitionTo(OrderStatus.PAID));
        assertEquals(ErrorCode.ORDER_STATUS_ILLEGAL, ex.getErrorCode());
        assertThrows(BizException.class,
                () -> OrderStatus.CLOSED.assertCanTransitionTo(OrderStatus.ISSUED));
        assertThrows(BizException.class,
                () -> OrderStatus.CANCELLED.assertCanTransitionTo(OrderStatus.ISSUED));

        // Refund completion and terminal states
        assertTrue(OrderStatus.REFUND_PENDING.canTransitionTo(OrderStatus.REFUNDED));
        assertTrue(OrderStatus.ISSUED.isTerminal());
        assertTrue(OrderStatus.REFUNDED.isTerminal());
        for (OrderStatus target : OrderStatus.values()) {
            assertFalse(OrderStatus.ISSUED.canTransitionTo(target));
            assertFalse(OrderStatus.REFUNDED.canTransitionTo(target));
        }

        // Code lookup
        assertEquals(OrderStatus.CLOSED, OrderStatus.fromCode(50));
        assertEquals(OrderStatus.REFUND_PENDING, OrderStatus.fromCode(60));
        assertThrows(IllegalArgumentException.class, () -> OrderStatus.fromCode(99));
    }

    @Test
    void paymentStatusShouldEnforceCasGuardsAndUnilateralConflictReversal() {
        assertTrue(PaymentStatus.PAY_INIT.canTransitionTo(PaymentStatus.PAY_SUCCESS));
        assertTrue(PaymentStatus.PAY_INIT.canTransitionTo(PaymentStatus.PAY_CLOSED));
        assertFalse(PaymentStatus.PAY_INIT.canTransitionTo(PaymentStatus.PAY_REFUNDED));

        // Late channel debit on PAY_CLOSED must go to PAY_REFUNDING, never PAY_SUCCESS
        assertFalse(PaymentStatus.PAY_CLOSED.canTransitionTo(PaymentStatus.PAY_SUCCESS));
        assertTrue(PaymentStatus.PAY_CLOSED.canTransitionTo(PaymentStatus.PAY_REFUNDING));

        assertTrue(PaymentStatus.PAY_SUCCESS.canTransitionTo(PaymentStatus.PAY_REFUNDING));
        assertTrue(PaymentStatus.PAY_REFUNDING.canTransitionTo(PaymentStatus.PAY_REFUNDED));
        assertTrue(PaymentStatus.PAY_REFUNDED.isTerminal());
        assertFalse(PaymentStatus.PAY_REFUNDED.canTransitionTo(PaymentStatus.PAY_SUCCESS));

        BizException ex = assertThrows(BizException.class,
                () -> PaymentStatus.PAY_CLOSED.assertCanTransitionTo(PaymentStatus.PAY_SUCCESS));
        assertEquals(ErrorCode.PAYMENT_STATUS_ILLEGAL, ex.getErrorCode());
    }

    @Test
    void refundOutboxStockAndReconcileEnumsShouldMatchSpec() {
        assertTrue(RefundStatus.INIT.canTransitionTo(RefundStatus.PROCESSING));
        assertTrue(RefundStatus.PROCESSING.canTransitionTo(RefundStatus.SUCCESS));
        assertTrue(RefundStatus.PROCESSING.canTransitionTo(RefundStatus.FAILED));
        assertTrue(RefundStatus.FAILED.canTransitionTo(RefundStatus.PROCESSING));
        assertFalse(RefundStatus.SUCCESS.canTransitionTo(RefundStatus.FAILED));

        assertTrue(OutboxStatus.PENDING.canTransitionTo(OutboxStatus.SENT));
        assertTrue(OutboxStatus.PENDING.canTransitionTo(OutboxStatus.DEAD));
        assertFalse(OutboxStatus.SENT.canTransitionTo(OutboxStatus.PENDING));
        assertTrue(OutboxStatus.DEAD.canTransitionTo(OutboxStatus.PENDING));

        assertEquals(StockOpType.FREEZE, StockOpType.fromCode(1));
        assertEquals(StockOpType.ROLLBACK, StockOpType.fromCode(2));
        assertEquals(StockOpType.CONFIRM, StockOpType.fromCode(3));

        assertTrue(ReconcileDiffType.CHANNEL_MORE.isAutoFixable());
        assertTrue(ReconcileDiffType.CONFLICT_UNREFUNDED.isAutoFixable());
        assertFalse(ReconcileDiffType.LOCAL_MORE.isAutoFixable());
        assertFalse(ReconcileDiffType.AMOUNT_DIFF.isAutoFixable());
    }
}
