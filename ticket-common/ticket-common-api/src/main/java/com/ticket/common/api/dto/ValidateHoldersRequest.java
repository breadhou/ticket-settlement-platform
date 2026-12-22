package com.ticket.common.api.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;
import java.util.List;

/**
 * Request DTO for validating real-name ticket holders belonging to a user.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ValidateHoldersRequest implements Serializable {

    private Long userId;
    private List<Long> holderIds;
}
