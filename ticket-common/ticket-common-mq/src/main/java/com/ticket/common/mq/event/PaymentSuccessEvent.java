package com.ticket.common.mq.event;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;

/**
 * Outbox reliable event for TOPIC_PAYMENT_SUCCESS (consumed by ticket-order).
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class PaymentSuccessEvent implements Serializable {

    private String payNo;
    private String orderNo;
    private Long userId;
    private String channelTradeNo;
    private Long amountFen;
    private Long paidAtEpochMs;
    private String traceId;
}
