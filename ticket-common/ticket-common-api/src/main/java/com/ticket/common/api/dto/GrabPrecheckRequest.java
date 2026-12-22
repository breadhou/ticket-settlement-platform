package com.ticket.common.api.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;
import java.util.List;

/**
 * Merged grab precheck request DTO combining real-name holder validation and atomic grab-token consumption.
 * Frozen in specs/02-api-and-feign-contracts.md (V2).
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class GrabPrecheckRequest implements Serializable {

    private Long eventId;
    private Long userId;
    private String grabToken;
    private List<Long> holderIds;
}
