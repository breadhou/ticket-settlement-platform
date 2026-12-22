package com.ticket.payment.controller;

import com.ticket.common.core.result.Result;
import com.ticket.common.core.trace.TraceIdConstants;
import com.ticket.payment.dto.CreatePaymentRequest;
import com.ticket.payment.dto.PaymentCallbackRequest;
import com.ticket.payment.dto.PaymentCreateResponse;
import com.ticket.payment.service.PaymentCallbackService;
import com.ticket.payment.service.PaymentService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Cashier payment creation & third-party channel callback endpoints (specs/02 section 3.4 interfaces 10 & 12).
 */
@RestController
@RequestMapping("/api/v1/payments")
@RequiredArgsConstructor
public class PaymentController {

    private final PaymentService paymentService;
    private final PaymentCallbackService paymentCallbackService;

    @PostMapping("/create")
    public Result<PaymentCreateResponse> createPayment(
            @RequestHeader(TraceIdConstants.HEADER_USER_ID) Long userId,
            @Valid @RequestBody CreatePaymentRequest request) {
        return Result.ok(paymentService.createPayment(userId, request));
    }

    @PostMapping("/callback")
    public Result<String> handleCallback(@Valid @RequestBody PaymentCallbackRequest request) {
        return Result.ok(paymentCallbackService.handleCallback(request));
    }
}
