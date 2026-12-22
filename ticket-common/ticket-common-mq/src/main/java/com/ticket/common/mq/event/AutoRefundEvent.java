package com.ticket.common.mq.event;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;

/**
 * Outbox reliable event for TOPIC_AUTO_REFUND (late payment conflict reversal / user refund / reconcile fix).
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class AutoRefundEvent implements Serializable {

    private String orderNo;
    private String payNo;
    private Long userId;
    private Long refundAmountFen;
    /**
     * LATE_PAY_CONFLICT / USER_APPLY / RECONCILE_FIX.
     */
    private String refundReason;
    private String traceId;
}
