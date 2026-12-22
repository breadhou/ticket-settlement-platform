package com.ticket.payment.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ticket.common.core.enums.OutboxStatus;
import com.ticket.common.core.id.SnowflakeIdGenerator;
import com.ticket.common.mq.trace.TraceIdMqHelper;
import com.ticket.payment.entity.OutboxMessageEntity;
import com.ticket.payment.mapper.OutboxMessageMapper;
import com.ticket.payment.metrics.PaymentMetrics;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;

/**
 * Transactional Outbox writer joining the caller's local database transaction.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class OutboxService {

    public static final String BIZ_TYPE_PAY_SUCCESS = "PAY_SUCCESS";
    public static final String BIZ_TYPE_REFUND_SUCCESS = "REFUND_SUCCESS";

    private final OutboxMessageMapper outboxMessageMapper;
    private final SnowflakeIdGenerator snowflakeIdGenerator;
    private final ObjectMapper objectMapper;
    private final PaymentMetrics paymentMetrics;

    public OutboxMessageEntity saveOutboxMessage(
            String bizType,
            String bizKey,
            String topic,
            String tag,
            Object eventPayload) {
        String payloadJson;
        try {
            payloadJson = objectMapper.writeValueAsString(eventPayload);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Failed to serialize outbox event payload for topic=" + topic, e);
        }

        String traceId = TraceIdMqHelper.currentTraceIdOrGenerate();
        String msgId = snowflakeIdGenerator.nextIdWithPrefix("MSG");
        LocalDateTime now = LocalDateTime.now();

        OutboxMessageEntity entity = OutboxMessageEntity.builder()
                .msgId(msgId)
                .bizType(bizType)
                .bizKey(bizKey)
                .topic(topic)
                .tag(tag == null ? "" : tag)
                .payload(payloadJson)
                .traceId(traceId)
                .status(OutboxStatus.PENDING.getCode())
                .retryCount(0)
                .nextRetryTime(now)
                .createdAt(now)
                .updatedAt(now)
                .build();

        outboxMessageMapper.insert(entity);
        paymentMetrics.incrementOutboxPending();
        log.info("Saved outbox message: msgId={}, topic={}, bizType={}, bizKey={}", msgId, topic, bizType, bizKey);
        return entity;
    }
}
