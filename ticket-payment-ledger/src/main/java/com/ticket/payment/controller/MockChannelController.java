package com.ticket.payment.controller;

import com.ticket.common.core.result.Result;
import com.ticket.payment.dto.MockChannelPayRequest;
import com.ticket.payment.dto.MockChannelPayResponse;
import com.ticket.payment.service.MockChannelService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Fault-injectable simulated third-party payment channel endpoint (specs/02 section 3.4 interface 11).
 */
@RestController
@RequestMapping("/api/v1/mock-channel")
@RequiredArgsConstructor
public class MockChannelController {

    private final MockChannelService mockChannelService;

    @PostMapping("/pay")
    public Result<MockChannelPayResponse> simulatePay(@Valid @RequestBody MockChannelPayRequest request) {
        return Result.ok(mockChannelService.simulatePay(request));
    }
}
