package com.ticket.user.controller;

import com.ticket.common.api.dto.GrabPrecheckRequest;
import com.ticket.common.api.dto.HolderInfoDTO;
import com.ticket.common.api.dto.ValidateHoldersRequest;
import com.ticket.common.core.exception.BizException;
import com.ticket.common.core.exception.ErrorCode;
import com.ticket.common.core.result.Result;
import com.ticket.user.service.GrabTokenService;
import com.ticket.user.service.HolderService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * Internal RPC endpoints strictly matching com.ticket.common.api.client.UserHolderFeignClient.
 */
@RestController
@RequestMapping("/internal/v1/users")
@RequiredArgsConstructor
public class UserInternalController {

    private final HolderService holderService;
    private final GrabTokenService grabTokenService;

    /**
     * V2 merged grab precheck (AC-PERF.1):
     * 1) Validates holder ownership via L1/L2 cache FIRST (does NOT consume grabToken if invalid).
     * 2) Atomically verifies and deletes grabToken via Redis Lua.
     */
    @PostMapping("/grab/precheck")
    public Result<List<HolderInfoDTO>> verifyGrabTokenAndHolders(@RequestBody GrabPrecheckRequest request) {
        if (request == null || request.getEventId() == null || request.getUserId() == null) {
            throw new BizException(ErrorCode.BAD_REQUEST, "eventId 与 userId 不能为空");
        }
        List<HolderInfoDTO> holders = holderService.validateAndGetHolders(
                ValidateHoldersRequest.builder()
                        .userId(request.getUserId())
                        .holderIds(request.getHolderIds())
                        .build());

        boolean tokenValid = grabTokenService.verifyAndConsumeGrabToken(
                request.getEventId(), request.getUserId(), request.getGrabToken());
        if (!tokenValid) {
            throw new BizException(ErrorCode.GRAB_TOKEN_INVALID);
        }
        return Result.ok(holders);
    }

    @PostMapping("/holders/validate")
    public Result<List<HolderInfoDTO>> validateAndGetHolders(@RequestBody ValidateHoldersRequest request) {
        return Result.ok(holderService.validateAndGetHolders(request));
    }

    @PostMapping("/grab-token/verify")
    public Result<Boolean> verifyAndConsumeGrabToken(
            @RequestParam("eventId") Long eventId,
            @RequestParam("userId") Long userId,
            @RequestParam("grabToken") String grabToken) {
        return Result.ok(grabTokenService.verifyAndConsumeGrabToken(eventId, userId, grabToken));
    }
}
