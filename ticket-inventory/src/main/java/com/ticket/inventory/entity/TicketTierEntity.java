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
@TableName("t_ticket_tier")
public class TicketTierEntity {

    @TableId(type = IdType.AUTO)
    private Long id;
    private Long tierId;
    private Long eventId;
    private String tierName;
    private Long priceFen;
    private Integer totalStock;
    private Integer bucketCount;
    private LocalDateTime createdAt;
}
