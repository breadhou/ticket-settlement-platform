package com.ticket.order.controller;

import com.ticket.common.core.enums.OrderStatus;
import com.ticket.common.core.result.Result;
import com.ticket.common.core.trace.TraceIdConstants;
import com.ticket.order.dto.CancelOrderResponse;
import com.ticket.order.dto.GrabOrderRequest;
import com.ticket.order.dto.GrabOrderResponse;
import com.ticket.order.dto.OrderDetailResponse;
import com.ticket.order.service.OrderGrabService;
import com.ticket.order.service.OrderStateMachineService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.concurrent.CompletableFuture;

/**
 * External REST API controller for ticket-order (specs/02 section 3.3).
 * POST /grab uses Servlet 3.1 CompletableFuture async dispatch to release Tomcat threads immediately.
 */
@RestController
@RequestMapping("/api/v1/orders")
@RequiredArgsConstructor
public class OrderController {

    private final OrderGrabService orderGrabService;
    private final OrderStateMachineService orderStateMachineService;

    @PostMapping("/grab")
    public CompletableFuture<ResponseEntity<Result<GrabOrderResponse>>> grabOrder(
            @RequestHeader(value = TraceIdConstants.HEADER_USER_ID, required = false) Long userId,
            @RequestHeader(value = TraceIdConstants.HEADER_IDEMPOTENCY_KEY, required = false) String idempotencyKey,
            @RequestHeader(value = TraceIdConstants.HEADER_GRAB_TOKEN, required = false) String grabToken,
            @Valid @RequestBody GrabOrderRequest request) {
        return orderGrabService.grabOrderAsync(userId, idempotencyKey, grabToken, request)
                .thenApply(response -> ResponseEntity
                        .status(HttpStatus.ACCEPTED)
                        .body(Result.ok("抢票请求已受理，正在异步出单", response)));
    }

    @GetMapping("/{orderNo}")
    public Result<OrderDetailResponse> getOrderDetail(
            @PathVariable("orderNo") String orderNo,
            @RequestHeader(value = TraceIdConstants.HEADER_USER_ID) Long userId) {
        return Result.ok(orderStateMachineService.getOrderDetail(orderNo, userId));
    }

    @PostMapping("/{orderNo}/cancel")
    public Result<CancelOrderResponse> cancelOrder(
            @PathVariable("orderNo") String orderNo,
            @RequestHeader(value = TraceIdConstants.HEADER_USER_ID) Long userId) {
        orderStateMachineService.closeOrCancelOrder(
                orderNo,
                OrderStatus.CANCELLED,
                OrderStateMachineService.CLOSE_REASON_USER_CANCEL,
                userId
        );
        return Result.ok(CancelOrderResponse.builder()
                .orderNo(orderNo)
                .status(OrderStatus.CANCELLED.getCode())
                .build());
    }
}
