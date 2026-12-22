package com.ticket.order.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * Response payload for POST /api/v1/orders/grab (HTTP 202 Accepted).
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class GrabOrderResponse {

    private String orderNo;
    private Integer hitBucket;
    private String status;
}
