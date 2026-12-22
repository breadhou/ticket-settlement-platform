package com.ticket.inventory.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;
import java.util.List;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class StockSnapshotResponse implements Serializable {

    public static final String STATUS_AVAILABLE = "AVAILABLE";
    public static final String STATUS_TIGHT = "TIGHT";
    public static final String STATUS_SOLD_OUT = "SOLD_OUT";

    private Long eventId;
    private List<TierStockSnapshotDTO> tiers;

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class TierStockSnapshotDTO implements Serializable {
        private Long tierId;
        private String tierName;
        private Integer remainingStock;
        private String stockStatus;
    }
}
