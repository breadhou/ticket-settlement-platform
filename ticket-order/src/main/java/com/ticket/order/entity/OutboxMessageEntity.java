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
 * Local transactional outbox message entity mapped to db_ticket_order.t_outbox_message.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@TableName("t_outbox_message")
public class OutboxMessageEntity {

    @TableId(type = IdType.AUTO)
    private Long id;
    private String msgId;
    private String bizType;
    private String bizKey;
    private String topic;
    private String tag;
    private String payload;
    private String traceId;
    private Integer status;
    private Integer retryCount;
    private LocalDateTime nextRetryTime;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
