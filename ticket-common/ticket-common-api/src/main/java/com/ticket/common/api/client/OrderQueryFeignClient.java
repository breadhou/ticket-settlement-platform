package com.ticket.common.api.client;

import com.ticket.common.api.dto.OrderSnapshotDTO;
import com.ticket.common.core.result.Result;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;

/**
 * Internal OpenFeign contract for ticket-order.
 * Frozen in specs/02-api-and-feign-contracts.md.
 */
@FeignClient(name = "ticket-order", path = "/internal/v1/orders")
public interface OrderQueryFeignClient {

    @GetMapping("/{orderNo}")
    Result<OrderSnapshotDTO> getOrderSnapshot(@PathVariable("orderNo") String orderNo);
}
