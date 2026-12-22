package com.ticket.common.api.client;

import com.ticket.common.api.dto.EventTierSnapshotDTO;
import com.ticket.common.core.result.Result;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;

/**
 * Internal OpenFeign contract for ticket-inventory.
 * Frozen in specs/02-api-and-feign-contracts.md.
 */
@FeignClient(name = "ticket-inventory", path = "/internal/v1/inventory")
public interface InventoryFeignClient {

    @GetMapping("/tiers/{tierId}")
    Result<EventTierSnapshotDTO> getTierSnapshot(@PathVariable("tierId") Long tierId);

    @GetMapping("/tiers/{tierId}/remaining")
    Result<Integer> getTierTotalRemainingStock(@PathVariable("tierId") Long tierId);
}
