package com.ticket.common.mq.event;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;

/**
 * Outbox reliable event for TOPIC_STOCK_DEDUCT_DB (MySQL bucket available -> frozen).
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class StockDeductDbEvent implements Serializable {

    private String orderNo;
    private Long tierId;
    private Integer bucketNo;
    private Integer ticketCount;
    private String traceId;
}
