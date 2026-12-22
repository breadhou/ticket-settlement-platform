package com.ticket.inventory.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;
import java.time.LocalDateTime;
import java.util.List;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class EventDetailResponse implements Serializable {

    private Long eventId;
    private String title;
    private String venue;
    private String city;
    private LocalDateTime showTime;
    private LocalDateTime saleStartTime;
    private LocalDateTime saleEndTime;
    private Integer perUserLimit;
    private Integer status;
    private List<TierDetailDTO> tiers;

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class TierDetailDTO implements Serializable {
        private Long tierId;
        private String tierName;
        private Long priceFen;
        private Integer totalStock;
        private Integer bucketCount;
    }
}
