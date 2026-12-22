package com.ticket.common.mq.event;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;
import java.util.List;

/**
 * Outbox reliable event for TOPIC_ORDER_ISSUED (consumed by inventory confirm & user notification).
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class OrderIssuedEvent implements Serializable {

    private String orderNo;
    private Long userId;
    private Long eventId;
    private Long tierId;
    private Integer bucketNo;
    private Integer ticketCount;
    private List<String> ticketCodes;
    private String traceId;
}
