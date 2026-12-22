package com.ticket.inventory.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@TableName("t_event")
public class EventEntity {

    @TableId(type = IdType.AUTO)
    private Long id;
    private Long eventId;
    private String title;
    private String venue;
    private String city;
    private LocalDateTime showTime;
    private LocalDateTime saleStartTime;
    private LocalDateTime saleEndTime;
    private Integer perUserLimit;
    private Integer status;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
