package com.ticket.inventory.controller;

import com.ticket.common.api.dto.EventTierSnapshotDTO;
import com.ticket.common.core.result.Result;
import com.ticket.inventory.service.StockWarmupAndQueryService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Internal RPC endpoints matching com.ticket.common.api.client.InventoryFeignClient.
 */
@RestController
@RequestMapping("/internal/v1/inventory")
@RequiredArgsConstructor
public class InventoryInternalController {

    private final StockWarmupAndQueryService stockWarmupAndQueryService;

    @GetMapping("/tiers/{tierId}")
    public Result<EventTierSnapshotDTO> getTierSnapshot(@PathVariable("tierId") Long tierId) {
        return Result.ok(stockWarmupAndQueryService.getTierSnapshot(tierId));
    }

    @GetMapping("/tiers/{tierId}/remaining")
    public Result<Integer> getTierTotalRemainingStock(@PathVariable("tierId") Long tierId) {
        return Result.ok(stockWarmupAndQueryService.getTierTotalRemainingStock(tierId));
    }
}
