package com.ticket.payment.mq;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ticket.common.mq.constants.MqTopicConstants;
import com.ticket.common.mq.event.AutoRefundEvent;
import com.ticket.common.mq.trace.TraceIdMqHelper;
import com.ticket.payment.service.RefundService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.rocketmq.common.message.MessageExt;
import org.apache.rocketmq.spring.annotation.RocketMQMessageListener;
import org.apache.rocketmq.spring.core.RocketMQListener;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;

/**
 * Consumes TOPIC_AUTO_REFUND (CG_PAYMENT_AUTO_REFUND) to execute idempotent original-route refund,
 * write reverse double-entry ledger entries, advance payment to PAY_REFUNDED(50),
 * and emit TOPIC_REFUND_SUCCESS Outbox.
 */
@Slf4j
@Component
@RequiredArgsConstructor
@RocketMQMessageListener(
        topic = MqTopicConstants.TOPIC_AUTO_REFUND,
        consumerGroup = MqTopicConstants.CG_PAYMENT_AUTO_REFUND
)
public class AutoRefundConsumer implements RocketMQListener<MessageExt> {

    private final RefundService refundService;
    private final ObjectMapper objectMapper;

    @Override
    public void onMessage(MessageExt messageExt) {
        try {
            String body = new String(messageExt.getBody(), StandardCharsets.UTF_8);
            AutoRefundEvent event = objectMapper.readValue(body, AutoRefundEvent.class);
            String traceId = TraceIdMqHelper.extractTraceId(messageExt.getProperties(), event.getTraceId());
            TraceIdMqHelper.runWithTraceId(traceId, () ->
                    refundService.handleAutoRefundEvent(event, messageExt.getMsgId()));
        } catch (Exception ex) {
            log.error("Failed to consume TOPIC_AUTO_REFUND: msgId={}", messageExt.getMsgId(), ex);
            throw new IllegalStateException("Consume TOPIC_AUTO_REFUND failed", ex);
        }
    }
}
