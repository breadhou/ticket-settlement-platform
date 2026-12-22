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
 * RocketMQ consumer idempotency log mapped to db_ticket_order.t_mq_consume_log.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@TableName("t_mq_consume_log")
public class MqConsumeLogEntity {

    @TableId(type = IdType.AUTO)
    private Long id;
    private String consumerGroup;
    private String idempotentKey;
    private String msgId;
    private Integer consumeStatus;
    private LocalDateTime createdAt;
}
