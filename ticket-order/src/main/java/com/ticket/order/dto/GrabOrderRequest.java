package com.ticket.order.dto;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

/**
 * Request body for POST /api/v1/orders/grab.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class GrabOrderRequest {

    @NotNull(message = "eventId不能为空")
    private Long eventId;

    @NotNull(message = "tierId不能为空")
    private Long tierId;

    @NotNull(message = "ticketCount不能为空")
    @Min(value = 1, message = "ticketCount必须大于0")
    private Integer ticketCount;

    @NotEmpty(message = "holderIds不能为空")
    private List<Long> holderIds;
}
