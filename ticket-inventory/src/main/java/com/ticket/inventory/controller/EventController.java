package com.ticket.inventory.controller;

import com.ticket.common.core.result.Result;
import com.ticket.inventory.dto.EventDetailResponse;
import com.ticket.inventory.dto.StockSnapshotResponse;
import com.ticket.inventory.service.EventCacheService;
import com.ticket.inventory.service.StockWarmupAndQueryService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/events")
@RequiredArgsConstructor
public class EventController {

    private final EventCacheService eventCacheService;
    private final StockWarmupAndQueryService stockWarmupAndQueryService;

    @GetMapping("/{eventId}")
    public Result<EventDetailResponse> getEventDetail(@PathVariable("eventId") Long eventId) {
        return Result.ok(eventCacheService.getEventDetail(eventId));
    }

    @GetMapping("/{eventId}/stock-snapshot")
    public Result<StockSnapshotResponse> getStockSnapshot(@PathVariable("eventId") Long eventId) {
        return Result.ok(stockWarmupAndQueryService.getStockSnapshot(eventId));
    }
}
