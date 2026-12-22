package com.ticket.inventory.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class WarmupResponse implements Serializable {

    private Long eventId;
    private Integer warmedTiers;
    private Integer totalBuckets;
    private Integer totalWarmedStock;
}
