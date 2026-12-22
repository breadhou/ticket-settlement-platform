package com.ticket.payment.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * Payment order entity mapped to db_ticket_payment.t_payment_order.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@TableName("t_payment_order")
public class PaymentOrderEntity {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String payNo;
    private String orderNo;
    private Long userId;
    private Long amountFen;
    private String channel;
    private String channelTradeNo;
    private Integer status;
    private LocalDateTime paidAt;
    private Integer version;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
