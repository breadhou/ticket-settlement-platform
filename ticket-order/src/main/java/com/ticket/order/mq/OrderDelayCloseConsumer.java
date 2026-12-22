package com.ticket.order.mq;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ticket.common.core.enums.OrderStatus;
import com.ticket.common.core.trace.TraceIdConstants;
import com.ticket.common.mq.constants.MqTopicConstants;
import com.ticket.common.mq.event.OrderDelayCloseEvent;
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
 * Consumer for 15-minute delayed TOPIC_ORDER_DELAY_CLOSE (AC-4.4).
 */
@Slf4j
@Component
@RocketMQMessageListener(
        topic = MqTopicConstants.TOPIC_ORDER_DELAY_CLOSE,
        consumerGroup = MqTopicConstants.CG_ORDER_DELAY_CLOSE
)
@RequiredArgsConstructor
public class OrderDelayCloseConsumer implements RocketMQListener<MessageExt> {

    private final OrderStateMachineService orderStateMachineService;
    private final ObjectMapper objectMapper;

    @Override
    public void onMessage(MessageExt messageExt) {
        String body = new String(messageExt.getBody(), StandardCharsets.UTF_8);
        OrderDelayCloseEvent event;
        try {
            event = objectMapper.readValue(body, OrderDelayCloseEvent.class);
        } catch (Exception ex) {
            log.error("Failed to deserialize OrderDelayCloseEvent, msgId={}", messageExt.getMsgId(), ex);
            throw new IllegalStateException("Failed to deserialize OrderDelayCloseEvent", ex);
        }

        String headerTraceId = messageExt.getProperty(TraceIdConstants.MQ_PROP_TRACE_ID);
        String traceId = (headerTraceId != null && !headerTraceId.isBlank()) ? headerTraceId : event.getTraceId();
        TraceIdMqHelper.runWithTraceId(traceId, () -> consumeEvent(event));
    }

    public void consumeEvent(OrderDelayCloseEvent event) {
        orderStateMachineService.closeOrCancelOrder(
                event.getOrderNo(),
                OrderStatus.CLOSED,
                OrderStateMachineService.CLOSE_REASON_TIMEOUT,
                null
        );
    }
}
