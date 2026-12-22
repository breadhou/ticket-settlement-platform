package com.ticket.common.mq.event;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;

/**
 * 15-minute delayed message payload for TOPIC_ORDER_DELAY_CLOSE.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class OrderDelayCloseEvent implements Serializable {

    private String orderNo;
    private Long userId;
    private Long eventId;
    private Long tierId;
    private Integer bucketNo;
    private Integer ticketCount;
    private String traceId;
}
