package com.ticket.order.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * Order main entity mapped to db_ticket_order.t_order.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@TableName("t_order")
public class OrderEntity {

    @TableId(type = IdType.AUTO)
    private Long id;
    private String orderNo;
    private Long userId;
    private Long eventId;
    private Long tierId;
    private Integer bucketNo;
    private Integer ticketCount;
    private Long unitPriceFen;
    private Long totalAmountFen;
    private Integer status;
    private Integer conflictFlag;
    private LocalDateTime expireTime;
    private LocalDateTime paidTime;
    private LocalDateTime closedTime;
    private Integer version;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
