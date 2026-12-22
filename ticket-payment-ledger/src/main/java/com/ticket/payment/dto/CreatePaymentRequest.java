package com.ticket.payment.dto;

import jakarta.validation.constraints.NotBlank;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * Request body for POST /api/v1/payments/create.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class CreatePaymentRequest {

    @NotBlank(message = "orderNo must not be blank")
    private String orderNo;

    /**
     * Payment channel: MOCK_PAY / ALIPAY / WECHAT. Defaults to MOCK_PAY.
     */
    private String channel;
}
