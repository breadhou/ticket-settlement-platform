package com.ticket.user.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class GrabTokenResponse {

    private Long eventId;
    private String grabToken;
    private long expireSeconds;
}
