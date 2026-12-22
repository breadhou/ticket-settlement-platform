package com.ticket.common.mq.outbox;

import com.ticket.common.core.enums.OutboxStatus;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * Common Transactional Outbox message DTO aligned with t_outbox_message table schema.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class OutboxMessageDTO implements Serializable {

    public static final int DEFAULT_MAX_RETRY = 10;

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

    public static OutboxMessageDTO createPending(
            String msgId, String bizType, String bizKey, String topic, String tag, String payload, String traceId) {
        LocalDateTime now = LocalDateTime.now();
        return OutboxMessageDTO.builder()
                .msgId(msgId)
                .bizType(bizType)
                .bizKey(bizKey)
                .topic(topic)
                .tag(tag == null ? "" : tag)
                .payload(payload)
                .traceId(traceId == null ? "" : traceId)
                .status(OutboxStatus.PENDING.getCode())
                .retryCount(0)
                .nextRetryTime(now)
                .createdAt(now)
                .updatedAt(now)
                .build();
    }

    /**
     * Computes exponential backoff next retry time: min(300s, 5s * 2^retryCount).
     */
    public static LocalDateTime computeNextRetryTime(int nextRetryCount) {
        long delaySeconds = Math.min(300L, 5L * (1L << Math.min(nextRetryCount, 10)));
        return LocalDateTime.now().plusSeconds(delaySeconds);
    }
}
