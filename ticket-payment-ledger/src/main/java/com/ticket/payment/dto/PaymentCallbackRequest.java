package com.ticket.payment.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * Request body for POST /api/v1/payments/callback.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class PaymentCallbackRequest {

    @NotBlank(message = "payNo must not be blank")
    private String payNo;

    @NotBlank(message = "orderNo must not be blank")
    private String orderNo;

    @NotBlank(message = "channelTradeNo must not be blank")
    private String channelTradeNo;

    @NotNull(message = "amountFen must not be null")
    private Long amountFen;

    @NotNull(message = "timestamp must not be null")
    private Long timestamp;

    @NotBlank(message = "signature must not be blank")
    private String signature;
}
