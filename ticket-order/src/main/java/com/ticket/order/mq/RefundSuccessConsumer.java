package com.ticket.order.mq;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ticket.common.core.trace.TraceIdConstants;
import com.ticket.common.mq.constants.MqTopicConstants;
import com.ticket.common.mq.event.RefundSuccessEvent;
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
 * Consumer for TOPIC_REFUND_SUCCESS (AC-4.5 & Gate-1 closure):
 * Advances REFUND_PENDING(60) or CLOSED(50)/CANCELLED(40) to terminal REFUNDED(70) and voids ticket items.
 */
@Slf4j
@Component
@RocketMQMessageListener(
        topic = MqTopicConstants.TOPIC_REFUND_SUCCESS,
        consumerGroup = MqTopicConstants.CG_ORDER_REFUND_SUCCESS
)
@RequiredArgsConstructor
public class RefundSuccessConsumer implements RocketMQListener<MessageExt> {

    private final OrderStateMachineService orderStateMachineService;
    private final ObjectMapper objectMapper;

    @Override
    public void onMessage(MessageExt messageExt) {
        String body = new String(messageExt.getBody(), StandardCharsets.UTF_8);
        RefundSuccessEvent event;
        try {
            event = objectMapper.readValue(body, RefundSuccessEvent.class);
        } catch (Exception ex) {
            log.error("Failed to deserialize RefundSuccessEvent, msgId={}", messageExt.getMsgId(), ex);
            throw new IllegalStateException("Failed to deserialize RefundSuccessEvent", ex);
        }

        String headerTraceId = messageExt.getProperty(TraceIdConstants.MQ_PROP_TRACE_ID);
        String traceId = (headerTraceId != null && !headerTraceId.isBlank()) ? headerTraceId : event.getTraceId();
        TraceIdMqHelper.runWithTraceId(traceId, () -> consumeEvent(event, messageExt.getMsgId()));
    }

    public void consumeEvent(RefundSuccessEvent event, String msgId) {
        orderStateMachineService.handleRefundSuccess(event, msgId);
    }
}
