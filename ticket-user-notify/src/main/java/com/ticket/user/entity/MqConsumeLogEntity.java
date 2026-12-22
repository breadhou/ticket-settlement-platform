package com.ticket.user.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * Mapped to db_ticket_user.t_mq_consume_log.
 * UNIQUE KEY uk_group_idem (consumer_group, idempotent_key).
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
