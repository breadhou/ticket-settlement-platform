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
 * Real-name order item & electronic ticket code entity mapped to db_ticket_order.t_order_item.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@TableName("t_order_item")
public class OrderItemEntity {

    @TableId(type = IdType.AUTO)
    private Long id;
    private String orderNo;
    private Long eventId;
    private Long holderId;
    private String holderName;
    private String idCardHash;
    private String ticketCode;
    private Integer itemStatus;
    private LocalDateTime createdAt;
}
