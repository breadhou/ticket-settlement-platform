package com.ticket.inventory.service;

import com.ticket.common.core.enums.OutboxStatus;
import com.ticket.common.core.trace.TraceIdConstants;
import com.ticket.common.mq.outbox.OutboxMessageDTO;
import com.ticket.inventory.config.InventoryMetrics;
import com.ticket.inventory.config.InventoryProperties;
import com.ticket.inventory.entity.OutboxMessageEntity;
import com.ticket.inventory.mapper.OutboxMessageMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.rocketmq.client.producer.SendResult;
import org.apache.rocketmq.client.producer.SendStatus;
import org.apache.rocketmq.spring.core.RocketMQTemplate;
import org.springframework.messaging.Message;
import org.springframework.messaging.support.MessageBuilder;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.List;

/**
 * Reliable Outbox poller for db_ticket_inventory (publishes TOPIC_CACHE_INVALIDATE).
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class OutboxRelayService {

    private final OutboxMessageMapper outboxMessageMapper;
    private final RocketMQTemplate rocketMQTemplate;
    private final InventoryProperties properties;
    private final InventoryMetrics inventoryMetrics;

    @Scheduled(fixedDelayString = "${ticket.inventory.outbox-poll-delay-ms:1000}")
    public void relayPendingMessages() {
        refreshPendingGauge();
        List<OutboxMessageEntity> pending = outboxMessageMapper.selectPendingMessages(properties.getOutboxBatchSize());
        if (pending == null || pending.isEmpty()) {
            return;
        }
        for (OutboxMessageEntity msg : pending) {
            try {
                String destination = (msg.getTag() != null && !msg.getTag().isBlank())
                        ? msg.getTopic() + ":" + msg.getTag()
                        : msg.getTopic();
                Message<String> rocketMsg = MessageBuilder.withPayload(msg.getPayload())
                        .setHeader(TraceIdConstants.MQ_PROP_TRACE_ID, msg.getTraceId() == null ? "" : msg.getTraceId())
                        .setHeader(TraceIdConstants.HEADER_TRACE_ID, msg.getTraceId() == null ? "" : msg.getTraceId())
                        .setHeader("KEYS", msg.getMsgId())
                        .build();
                SendResult sendResult = rocketMQTemplate.syncSend(destination, rocketMsg);
                if (sendResult != null && sendResult.getSendStatus() == SendStatus.SEND_OK) {
                    outboxMessageMapper.markSent(msg.getId());
                } else {
                    handleFailure(msg, new IllegalStateException("Unexpected send status: " + sendResult));
                }
            } catch (Exception ex) {
                handleFailure(msg, ex);
            }
        }
        refreshPendingGauge();
    }

    private void handleFailure(OutboxMessageEntity msg, Exception ex) {
        int nextRetry = (msg.getRetryCount() == null ? 0 : msg.getRetryCount()) + 1;
        int targetStatus = nextRetry >= properties.getOutboxMaxRetry()
                ? OutboxStatus.DEAD.getCode()
                : OutboxStatus.PENDING.getCode();
        LocalDateTime nextRetryTime = OutboxMessageDTO.computeNextRetryTime(nextRetry);
        outboxMessageMapper.markRetry(msg.getId(), targetStatus, nextRetry, nextRetryTime);
        log.warn("Outbox send failed: id={}, msgId={}, topic={}, retry={}, targetStatus={}",
                msg.getId(), msg.getMsgId(), msg.getTopic(), nextRetry, targetStatus, ex);
    }

    private void refreshPendingGauge() {
        try {
            inventoryMetrics.setOutboxPendingCount(outboxMessageMapper.countPending());
        } catch (Exception ex) {
            log.debug("Failed to refresh outbox pending gauge", ex);
        }
    }
}
