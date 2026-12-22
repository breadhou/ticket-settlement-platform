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
 * Refund order entity mapped to db_ticket_payment.t_refund_order.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@TableName("t_refund_order")
public class RefundOrderEntity {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String refundNo;
    private String payNo;
    private String orderNo;
    private Long refundAmountFen;
    private String refundReason;
    private String channelRefundNo;
    private Integer status;
    private LocalDateTime refundedAt;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
