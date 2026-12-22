package com.ticket.payment.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * Request body for POST /api/v1/mock-channel/pay (compatible with specs/02 and chaos_drills.ps1).
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class MockChannelPayRequest {

    @NotBlank(message = "payNo must not be blank")
    private String payNo;

    /**
     * Optional; filled from local t_payment_order if omitted.
     */
    private String orderNo;

    /**
     * Optional; filled from local t_payment_order if omitted.
     */
    private Long amountFen;

    /**
     * Seconds to delay callback dispatch (e.g. 910s to simulate late payment after 15-min timeout close).
     */
    @Min(value = 0, message = "delaySeconds must be >= 0")
    @Builder.Default
    private Integer delaySeconds = 0;

    /**
     * Number of concurrent duplicate callbacks to dispatch (e.g. 10 for duplicate callback storm drill).
     */
    @Min(value = 1, message = "repeatCount must be >= 1")
    @Max(value = 100, message = "repeatCount must be <= 100")
    @Builder.Default
    private Integer repeatCount = 1;

    /**
     * If true, writes real channel bill to t_mock_channel_bill but intentionally drops callback (Drill 3).
     */
    @Builder.Default
    private Boolean dropCallback = false;

    /**
     * Optional custom channel trade number (supported by chaos_drills.ps1); auto-generated if omitted.
     */
    private String channelTradeNo;
}
