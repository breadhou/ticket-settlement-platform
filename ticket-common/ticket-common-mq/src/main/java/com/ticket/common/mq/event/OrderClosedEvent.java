package com.ticket.common.mq.event;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;

/**
 * Outbox reliable event for TOPIC_ORDER_CLOSED (consumed by inventory rollback & payment close).
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class OrderClosedEvent implements Serializable {

    private String orderNo;
    private String idempotencyKey;
    private Long userId;
    private Long eventId;
    private Long tierId;
    private Integer bucketNo;
    private Integer ticketCount;
    /**
     * TIMEOUT_CLOSE or USER_CANCEL.
     */
    private String closeReason;
    private String traceId;
}
