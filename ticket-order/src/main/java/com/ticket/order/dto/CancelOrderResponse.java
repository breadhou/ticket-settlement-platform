package com.ticket.order.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * Response payload for POST /api/v1/orders/{orderNo}/cancel.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class CancelOrderResponse {

    private String orderNo;
    private Integer status;
}
