package com.ticket.common.mq.event;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;
import java.util.List;

/**
 * RocketMQ transaction message payload for TOPIC_ORDER_CREATE.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class OrderCreateTxEvent implements Serializable {

    private String orderNo;
    private String idempotencyKey;
    private Long userId;
    private Long eventId;
    private Long tierId;
    private Integer bucketNo;
    private Integer ticketCount;
    private Long unitPriceFen;
    private Long totalAmountFen;
    private List<OrderHolderSnapshot> holders;
    private String traceId;
    private Long createdAtEpochMs;

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class OrderHolderSnapshot implements Serializable {
        private Long holderId;
        private String realName;
        private String idCardHash;
    }
}
