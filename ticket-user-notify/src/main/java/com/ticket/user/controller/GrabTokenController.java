package com.ticket.user.controller;

import com.ticket.common.core.result.Result;
import com.ticket.common.core.trace.TraceIdConstants;
import com.ticket.user.dto.GrabTokenRequest;
import com.ticket.user.dto.GrabTokenResponse;
import com.ticket.user.service.GrabTokenService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Anti-bot short-lived grab token issuing endpoint (routed ahead of /api/v1/orders/** at gateway).
 */
@RestController
@RequestMapping("/api/v1/orders")
@RequiredArgsConstructor
public class GrabTokenController {

    private final GrabTokenService grabTokenService;

    @PostMapping("/grab-token")
    public Result<GrabTokenResponse> issueGrabToken(
            @RequestHeader(TraceIdConstants.HEADER_USER_ID) Long userId,
            @Valid @RequestBody GrabTokenRequest request) {
        return Result.ok(grabTokenService.issueGrabToken(request.getEventId(), userId));
    }
}
