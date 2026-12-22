package com.ticket.inventory.controller;

import com.ticket.common.core.result.Result;
import com.ticket.inventory.dto.EventDetailResponse;
import com.ticket.inventory.dto.EventUpdateRequest;
import com.ticket.inventory.dto.WarmupResponse;
import com.ticket.inventory.service.EventCacheService;
import com.ticket.inventory.service.StockWarmupAndQueryService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Admin event endpoints for stock bucket warmup and metadata updates.
 */
@RestController
@RequestMapping("/api/v1/admin/events")
@RequiredArgsConstructor
public class AdminEventController {

    private final StockWarmupAndQueryService stockWarmupAndQueryService;
    private final EventCacheService eventCacheService;

    @PostMapping("/{eventId}/warmup")
    public Result<WarmupResponse> warmupEvent(@PathVariable("eventId") Long eventId) {
        return Result.ok(stockWarmupAndQueryService.warmupEvent(eventId));
    }

    @PutMapping("/{eventId}")
    public Result<EventDetailResponse> updateEvent(
            @PathVariable("eventId") Long eventId,
            @Valid @RequestBody EventUpdateRequest request) {
        return Result.ok(eventCacheService.updateEvent(eventId, request));
    }
}
