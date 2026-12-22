package com.ticket.inventory.dto;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;
import java.time.LocalDateTime;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class EventUpdateRequest implements Serializable {

    @Size(max = 128, message = "演出名称长度不能超过128")
    private String title;

    @Size(max = 128, message = "场馆名称长度不能超过128")
    private String venue;

    @Size(max = 32, message = "城市长度不能超过32")
    private String city;

    private LocalDateTime showTime;
    private LocalDateTime saleStartTime;
    private LocalDateTime saleEndTime;

    @Min(value = 1, message = "单用户限购张数必须大于0")
    private Integer perUserLimit;

    private Integer status;
}
