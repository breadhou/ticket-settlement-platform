package com.ticket.payment.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * Response payload for POST /api/v1/mock-channel/pay.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class MockChannelPayResponse {

    private String channelTradeNo;
    private String payNo;
    private Integer scheduledCallbacks;
    private Boolean dropCallback;
}
