package com.ticket.payment.mq;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ticket.common.mq.constants.MqTopicConstants;
import com.ticket.common.mq.event.OrderClosedEvent;
import com.ticket.common.mq.trace.TraceIdMqHelper;
import com.ticket.payment.service.PaymentService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.rocketmq.common.message.MessageExt;
import org.apache.rocketmq.spring.annotation.RocketMQMessageListener;
import org.apache.rocketmq.spring.core.RocketMQListener;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;

/**
 * Consumes TOPIC_ORDER_CLOSED (CG_PAYMENT_ORDER_CLOSED) to close unpaid PAY_INIT payment orders.
 */
@Slf4j
@Component
@RequiredArgsConstructor
@RocketMQMessageListener(
        topic = MqTopicConstants.TOPIC_ORDER_CLOSED,
        consumerGroup = MqTopicConstants.CG_PAYMENT_ORDER_CLOSED
)
public class OrderClosedConsumer implements RocketMQListener<MessageExt> {

    private final PaymentService paymentService;
    private final ObjectMapper objectMapper;

    @Override
    public void onMessage(MessageExt messageExt) {
        try {
            String body = new String(messageExt.getBody(), StandardCharsets.UTF_8);
            OrderClosedEvent event = objectMapper.readValue(body, OrderClosedEvent.class);
            String traceId = TraceIdMqHelper.extractTraceId(messageExt.getProperties(), event.getTraceId());
            TraceIdMqHelper.runWithTraceId(traceId, () ->
                    paymentService.handleOrderClosedEvent(event, messageExt.getMsgId()));
        } catch (Exception ex) {
            log.error("Failed to consume TOPIC_ORDER_CLOSED: msgId={}", messageExt.getMsgId(), ex);
            throw new IllegalStateException("Consume TOPIC_ORDER_CLOSED failed", ex);
        }
    }
}
