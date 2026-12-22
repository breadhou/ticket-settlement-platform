package com.ticket.common.api.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;

/**
 * Real-name ticket holder DTO (ID card is masked and SHA-256 hashed).
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class HolderInfoDTO implements Serializable {

    private Long holderId;
    private Long userId;
    private String realName;
    private String idCardMask;
    private String idCardHash;
}
