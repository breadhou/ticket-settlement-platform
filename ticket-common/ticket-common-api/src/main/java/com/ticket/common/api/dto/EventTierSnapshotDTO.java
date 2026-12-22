package com.ticket.common.api.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * Event and ticket tier metadata snapshot returned by ticket-inventory for order validation.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class EventTierSnapshotDTO implements Serializable {

    private Long eventId;
    private Long tierId;
    private String eventTitle;
    private String tierName;
    private Long priceFen;
    private Integer perUserLimit;
    private Integer bucketCount;
    private Integer eventStatus;
    private LocalDateTime saleStartTime;
    private LocalDateTime saleEndTime;
}
