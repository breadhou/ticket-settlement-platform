package com.ticket.common.api.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * Order snapshot DTO returned by ticket-order to ticket-payment-ledger for cashier and reconciliation.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class OrderSnapshotDTO implements Serializable {

    private String orderNo;
    private Long userId;
    private Long eventId;
    private Long tierId;
    private Integer bucketNo;
    private Integer ticketCount;
    private Long unitPriceFen;
    private Long totalAmountFen;
    private Integer status;
    private Integer conflictFlag;
    private LocalDateTime expireTime;
}
