package com.ticket.common.mq.event;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;

/**
 * Outbox reliable event for TOPIC_REFUND_SUCCESS published by ticket-payment-ledger
 * after original-route refund completes (LATE_PAY_CONFLICT / RECONCILE_FIX / USER_APPLY).
 * Consumed by ticket-order (to advance order to REFUNDED(70)) and ticket-user-notify (refund notification).
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class RefundSuccessEvent implements Serializable {

    private String refundNo;
    private String payNo;
    private String orderNo;
    private Long userId;
    private Long refundAmountFen;
    /**
     * LATE_PAY_CONFLICT / RECONCILE_FIX / USER_APPLY.
     */
    private String refundReason;
    private String channelRefundNo;
    private Long refundedAtEpochMs;
    private String traceId;
}
