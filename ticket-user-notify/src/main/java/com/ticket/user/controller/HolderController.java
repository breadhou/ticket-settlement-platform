package com.ticket.user.controller;

import com.ticket.common.api.dto.HolderInfoDTO;
import com.ticket.common.core.result.Result;
import com.ticket.common.core.trace.TraceIdConstants;
import com.ticket.user.dto.CreateHolderRequest;
import com.ticket.user.service.HolderService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * Real-name ticket holder REST controller (protected by gateway JWT filter).
 */
@RestController
@RequestMapping("/api/v1/holders")
@RequiredArgsConstructor
public class HolderController {

    private final HolderService holderService;

    @PostMapping
    public Result<HolderInfoDTO> addHolder(
            @RequestHeader(TraceIdConstants.HEADER_USER_ID) Long userId,
            @Valid @RequestBody CreateHolderRequest request) {
        return Result.ok(holderService.addHolder(userId, request));
    }

    @GetMapping
    public Result<List<HolderInfoDTO>> listHolders(
            @RequestHeader(TraceIdConstants.HEADER_USER_ID) Long userId) {
        return Result.ok(holderService.listHolders(userId));
    }
}
