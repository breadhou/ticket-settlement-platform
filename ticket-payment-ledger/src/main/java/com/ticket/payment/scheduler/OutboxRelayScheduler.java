package com.ticket.payment.scheduler;

import com.ticket.common.core.enums.OutboxStatus;
import com.ticket.common.core.trace.TraceIdConstants;
import com.ticket.common.mq.outbox.OutboxMessageDTO;
import com.ticket.common.mq.trace.TraceIdMqHelper;
import com.ticket.payment.config.PaymentProperties;
import com.ticket.payment.entity.OutboxMessageEntity;
import com.ticket.payment.mapper.OutboxMessageMapper;
import com.ticket.payment.metrics.PaymentMetrics;
import lombok.extern.slf4j.Slf4j;
import org.apache.rocketmq.spring.core.RocketMQTemplate;
import org.apache.rocketmq.spring.support.RocketMQHeaders;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.messaging.Message;
import org.springframework.messaging.support.MessageBuilder;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.util.List;

/**
 * Transactional Outbox poller relaying t_outbox_message rows to RocketMQ with exponential backoff
 * and updating ticket_outbox_pending_gauge.
 */
@Slf4j
@Component
public class OutboxRelayScheduler {

    private final OutboxMessageMapper outboxMessageMapper;
    private final ObjectProvider<RocketMQTemplate> rocketMQTemplateProvider;
    private final PaymentProperties paymentProperties;
    private final PaymentMetrics paymentMetrics;

    public OutboxRelayScheduler(
            OutboxMessageMapper outboxMessageMapper,
            ObjectProvider<RocketMQTemplate> rocketMQTemplateProvider,
            PaymentProperties paymentProperties,
            PaymentMetrics paymentMetrics) {
        this.outboxMessageMapper = outboxMessageMapper;
        this.rocketMQTemplateProvider = rocketMQTemplateProvider;
        this.paymentProperties = paymentProperties;
        this.paymentMetrics = paymentMetrics;
    }

    @Scheduled(fixedDelayString = "${ticket.payment.outbox.poll-fixed-delay-ms:1000}")
    public void relayPendingMessages() {
        long pendingCount = outboxMessageMapper.countPending();
        paymentMetrics.updateOutboxPendingGauge(pendingCount);
        if (pendingCount <= 0L) {
            return;
        }

        RocketMQTemplate rocketMQTemplate = rocketMQTemplateProvider.getIfAvailable();
        if (rocketMQTemplate == null) {
            log.debug("RocketMQTemplate unavailable, deferring {} pending outbox messages", pendingCount);
            return;
        }

        int batchSize = paymentProperties.getOutbox().getBatchSize();
        List<OutboxMessageEntity> dueMessages =
                outboxMessageMapper.selectDuePendingMessages(LocalDateTime.now(), batchSize);
        for (OutboxMessageEntity msg : dueMessages) {
            TraceIdMqHelper.runWithTraceId(msg.getTraceId(), () -> sendSingleMessage(rocketMQTemplate, msg));
        }

        paymentMetrics.updateOutboxPendingGauge(outboxMessageMapper.countPending());
    }

    private void sendSingleMessage(RocketMQTemplate rocketMQTemplate, OutboxMessageEntity msg) {
        String destination = StringUtils.hasText(msg.getTag())
                ? msg.getTopic() + ":" + msg.getTag()
                : msg.getTopic();
        String traceId = StringUtils.hasText(msg.getTraceId())
                ? msg.getTraceId()
                : TraceIdConstants.generateTraceId();

        try {
            Message<String> mqMessage = MessageBuilder.withPayload(msg.getPayload())
                    .setHeader(RocketMQHeaders.KEYS, msg.getMsgId())
                    .setHeader(TraceIdConstants.MQ_PROP_TRACE_ID, traceId)
                    .setHeader(TraceIdConstants.HEADER_TRACE_ID, traceId)
                    .build();

            rocketMQTemplate.syncSend(destination, mqMessage);
            int updated = outboxMessageMapper.casMarkSent(msg.getId());
            if (updated == 1) {
                paymentMetrics.decrementOutboxPending();
            }
            log.info("Relayed outbox message: msgId={}, topic={}, bizKey={}",
                    msg.getMsgId(), msg.getTopic(), msg.getBizKey());
        } catch (Exception ex) {
            int nextRetry = (msg.getRetryCount() == null ? 0 : msg.getRetryCount()) + 1;
            int maxRetry = paymentProperties.getOutbox().getMaxRetry();
            int nextStatus = nextRetry >= maxRetry
                    ? OutboxStatus.DEAD.getCode()
                    : OutboxStatus.PENDING.getCode();
            LocalDateTime nextRetryTime = OutboxMessageDTO.computeNextRetryTime(nextRetry);

            outboxMessageMapper.casMarkRetryOrDead(msg.getId(), nextStatus, nextRetry, nextRetryTime);
            log.error("Failed to relay outbox message: msgId={}, topic={}, retryCount={}/{}, status={}, err={}",
                    msg.getMsgId(), msg.getTopic(), nextRetry, maxRetry, nextStatus, ex.getMessage());
        }
    }
}
