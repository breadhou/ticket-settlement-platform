package com.ticket.order.mq;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ticket.common.core.trace.TraceIdConstants;
import com.ticket.common.mq.constants.MqTopicConstants;
import com.ticket.common.mq.event.PaymentSuccessEvent;
import com.ticket.common.mq.trace.TraceIdMqHelper;
import com.ticket.order.service.OrderStateMachineService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.rocketmq.common.message.MessageExt;
import org.apache.rocketmq.spring.annotation.RocketMQMessageListener;
import org.apache.rocketmq.spring.core.RocketMQListener;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;

/**
 * Consumer for TOPIC_PAYMENT_SUCCESS (AC-4.5):
 * Advances UNPAID -> PAID -> ISSUED, or routes CLOSED/CANCELLED late payment conflicts to REFUND_PENDING + TOPIC_AUTO_REFUND.
 */
@Slf4j
@Component
@RocketMQMessageListener(
        topic = MqTopicConstants.TOPIC_PAYMENT_SUCCESS,
        consumerGroup = MqTopicConstants.CG_ORDER_PAYMENT_SUCCESS
)
@RequiredArgsConstructor
public class PaymentSuccessConsumer implements RocketMQListener<MessageExt> {

    private final OrderStateMachineService orderStateMachineService;
    private final ObjectMapper objectMapper;

    @Override
    public void onMessage(MessageExt messageExt) {
        String body = new String(messageExt.getBody(), StandardCharsets.UTF_8);
        PaymentSuccessEvent event;
        try {
            event = objectMapper.readValue(body, PaymentSuccessEvent.class);
        } catch (Exception ex) {
            log.error("Failed to deserialize PaymentSuccessEvent, msgId={}", messageExt.getMsgId(), ex);
            throw new IllegalStateException("Failed to deserialize PaymentSuccessEvent", ex);
        }

        String headerTraceId = messageExt.getProperty(TraceIdConstants.MQ_PROP_TRACE_ID);
        String traceId = (headerTraceId != null && !headerTraceId.isBlank()) ? headerTraceId : event.getTraceId();
        TraceIdMqHelper.runWithTraceId(traceId, () -> consumeEvent(event, messageExt.getMsgId()));
    }

    public void consumeEvent(PaymentSuccessEvent event, String msgId) {
        orderStateMachineService.handlePaymentSuccess(event, msgId);
    }
}
