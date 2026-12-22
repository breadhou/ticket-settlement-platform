package com.ticket.order.controller;

import com.ticket.common.api.dto.OrderSnapshotDTO;
import com.ticket.common.core.result.Result;
import com.ticket.order.service.OrderStateMachineService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Internal OpenFeign endpoint backing OrderQueryFeignClient (/internal/v1/orders/{orderNo}).
 */
@RestController
@RequestMapping("/internal/v1/orders")
@RequiredArgsConstructor
public class OrderInternalController {

    private final OrderStateMachineService orderStateMachineService;

    @GetMapping("/{orderNo}")
    public Result<OrderSnapshotDTO> getOrderSnapshot(@PathVariable("orderNo") String orderNo) {
        return Result.ok(orderStateMachineService.getOrderSnapshot(orderNo));
    }
}
