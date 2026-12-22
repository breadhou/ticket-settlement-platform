package com.ticket.order.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ticket.common.core.enums.OutboxStatus;
import com.ticket.common.core.id.SnowflakeIdGenerator;
import com.ticket.common.mq.outbox.OutboxMessageDTO;
import com.ticket.common.mq.trace.TraceIdMqHelper;
import com.ticket.order.config.OrderExecutorConfig;
import com.ticket.order.config.OrderProperties;
import com.ticket.order.entity.OutboxMessageEntity;
import com.ticket.order.mapper.OutboxMessageMapper;
import com.ticket.order.metrics.OrderMetrics;
import lombok.extern.slf4j.Slf4j;
import org.apache.rocketmq.spring.core.RocketMQTemplate;
import org.apache.rocketmq.spring.support.RocketMQHeaders;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.messaging.Message;
import org.springframework.messaging.support.MessageBuilder;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/**
 * Transactional Outbox persistence, post-commit async push, and exponential-backoff relay.
 */
@Slf4j
@Service
public class OrderOutboxService {

    private final OutboxMessageMapper outboxMessageMapper;
    private final RocketMQTemplate rocketMQTemplate;
    private final ObjectMapper objectMapper;
    private final SnowflakeIdGenerator snowflakeIdGenerator;
    private final ThreadPoolTaskExecutor outboxSendExecutor;
    private final OrderProperties orderProperties;
    private final OrderMetrics orderMetrics;

    public OrderOutboxService(OutboxMessageMapper outboxMessageMapper,
                              RocketMQTemplate rocketMQTemplate,
                              ObjectMapper objectMapper,
                              SnowflakeIdGenerator snowflakeIdGenerator,
                              @Qualifier(OrderExecutorConfig.OUTBOX_SEND_EXECUTOR_BEAN) ThreadPoolTaskExecutor outboxSendExecutor,
                              OrderProperties orderProperties,
                              OrderMetrics orderMetrics) {
        this.outboxMessageMapper = outboxMessageMapper;
        this.rocketMQTemplate = rocketMQTemplate;
        this.objectMapper = objectMapper;
        this.snowflakeIdGenerator = snowflakeIdGenerator;
        this.outboxSendExecutor = outboxSendExecutor;
        this.orderProperties = orderProperties;
        this.orderMetrics = orderMetrics;
    }

    /**
     * Persists a PENDING outbox record inside the caller's active DB transaction and
     * schedules an immediate best-effort async send after transaction commit.
     */
    public OutboxMessageEntity saveAndScheduleAsyncSend(String bizType,
                                                        String bizKey,
                                                        String topic,
                                                        Object eventPayload,
                                                        String traceId) {
        String effectiveTraceId = (traceId == null || traceId.isBlank())
                ? TraceIdMqHelper.currentTraceIdOrGenerate()
                : traceId;
        String payloadJson = serializePayload(eventPayload);
        String msgId = snowflakeIdGenerator.nextIdWithPrefix("OBX");
        LocalDateTime now = LocalDateTime.now();

        OutboxMessageEntity entity = OutboxMessageEntity.builder()
                .msgId(msgId)
                .bizType(bizType)
                .bizKey(bizKey)
                .topic(topic)
                .tag("")
                .payload(payloadJson)
                .traceId(effectiveTraceId)
                .status(OutboxStatus.PENDING.getCode())
                .retryCount(0)
                .nextRetryTime(now)
                .createdAt(now)
                .updatedAt(now)
                .build();

        outboxMessageMapper.insert(entity);
        registerPostCommitSend(entity);
        return entity;
    }

    private void registerPostCommitSend(OutboxMessageEntity entity) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    submitAsyncSend(entity);
                }
            });
        } else {
            submitAsyncSend(entity);
        }
    }

    public void submitAsyncSend(OutboxMessageEntity entity) {
        try {
            outboxSendExecutor.execute(() -> sendSingleOutbox(entity));
        } catch (Exception ex) {
            log.warn("Async outbox submit rejected for msgId={}, scheduled relay will retry: {}",
                    entity.getMsgId(), ex.getMessage());
        }
    }

    public void dispatchPendingOutbox() {
        List<OutboxMessageEntity> pendingList = outboxMessageMapper.selectPendingBatch(
                LocalDateTime.now(), orderProperties.getOutboxBatchSize());
        if (pendingList != null && !pendingList.isEmpty()) {
            for (OutboxMessageEntity entity : pendingList) {
                sendSingleOutbox(entity);
            }
        }
        try {
            orderMetrics.setOutboxPendingCount(outboxMessageMapper.countPending());
        } catch (Exception ex) {
            log.warn("Failed to refresh ticket_outbox_pending_gauge: {}", ex.getMessage());
        }
    }

    public boolean sendSingleOutbox(OutboxMessageEntity entity) {
        return TraceIdMqHelper.supplyWithTraceId(entity.getTraceId(), () -> {
            try {
                String destination = (entity.getTag() != null && !entity.getTag().isBlank())
                        ? entity.getTopic() + ":" + entity.getTag()
                        : entity.getTopic();

                MessageBuilder<String> builder = MessageBuilder.withPayload(entity.getPayload())
                        .setHeader(RocketMQHeaders.KEYS, entity.getBizKey());
                Map<String, Object> traceHeaders = TraceIdMqHelper.buildTraceHeaders(entity.getTraceId());
                traceHeaders.forEach(builder::setHeader);
                Message<String> message = builder.build();

                rocketMQTemplate.syncSend(destination, message);
                outboxMessageMapper.markSent(entity.getMsgId());
                log.info("Outbox message delivered: msgId={}, topic={}, bizKey={}",
                        entity.getMsgId(), entity.getTopic(), entity.getBizKey());
                return true;
            } catch (Exception ex) {
                int currentRetry = entity.getRetryCount() == null ? 0 : entity.getRetryCount();
                int nextRetry = currentRetry + 1;
                if (nextRetry >= orderProperties.getOutboxMaxRetry()) {
                    outboxMessageMapper.markDead(entity.getMsgId(), nextRetry);
                    log.error("Outbox message reached max retry ({}) and marked DEAD: msgId={}, topic={}, bizKey={}",
                            nextRetry, entity.getMsgId(), entity.getTopic(), entity.getBizKey(), ex);
                } else {
                    LocalDateTime nextRetryTime = OutboxMessageDTO.computeNextRetryTime(nextRetry);
                    outboxMessageMapper.markRetryFailed(entity.getMsgId(), nextRetry, nextRetryTime);
                    log.warn("Outbox message delivery failed (retry {}/{}), nextRetryTime={}: msgId={}, topic={}, bizKey={}, err={}",
                            nextRetry, orderProperties.getOutboxMaxRetry(), nextRetryTime,
                            entity.getMsgId(), entity.getTopic(), entity.getBizKey(), ex.getMessage());
                }
                return false;
            }
        });
    }

    private String serializePayload(Object payload) {
        if (payload instanceof String s) {
            return s;
        }
        try {
            return objectMapper.writeValueAsString(payload);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Failed to serialize outbox payload", ex);
        }
    }
}
