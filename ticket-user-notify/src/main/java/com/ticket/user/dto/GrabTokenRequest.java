package com.ticket.user.dto;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@NoArgsConstructor
@AllArgsConstructor
public class GrabTokenRequest {

    @NotNull(message = "eventId 不能为空")
    @Positive(message = "eventId 必须为正整数")
    private Long eventId;
}
