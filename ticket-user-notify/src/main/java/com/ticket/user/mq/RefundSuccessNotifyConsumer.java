package com.ticket.user.mq;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ticket.common.mq.constants.MqTopicConstants;
import com.ticket.common.mq.event.RefundSuccessEvent;
import com.ticket.common.mq.trace.TraceIdMqHelper;
import com.ticket.user.service.NotificationConsumeService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.rocketmq.common.message.MessageExt;
import org.apache.rocketmq.spring.annotation.RocketMQMessageListener;
import org.apache.rocketmq.spring.core.RocketMQListener;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;

/**
 * RocketMQ consumer for TOPIC_REFUND_SUCCESS delivering idempotent refund notifications.
 */
@Slf4j
@Component
@RequiredArgsConstructor
@RocketMQMessageListener(
        topic = MqTopicConstants.TOPIC_REFUND_SUCCESS,
        consumerGroup = MqTopicConstants.CG_USER_REFUND_SUCCESS)
public class RefundSuccessNotifyConsumer implements RocketMQListener<MessageExt> {

    private final ObjectMapper objectMapper;
    private final NotificationConsumeService consumeService;

    @Override
    public void onMessage(MessageExt message) {
        try {
            String body = new String(message.getBody(), StandardCharsets.UTF_8);
            RefundSuccessEvent event = objectMapper.readValue(body, RefundSuccessEvent.class);
            String traceId = TraceIdMqHelper.extractTraceId(message.getProperties(), event.getTraceId());
            TraceIdMqHelper.runWithTraceId(traceId, () -> consumeService.handleRefundSuccess(event, message.getMsgId()));
        } catch (Exception ex) {
            log.error("Failed to process TOPIC_REFUND_SUCCESS message msgId={}", message.getMsgId(), ex);
            throw new IllegalStateException("Failed to consume TOPIC_REFUND_SUCCESS", ex);
        }
    }
}
