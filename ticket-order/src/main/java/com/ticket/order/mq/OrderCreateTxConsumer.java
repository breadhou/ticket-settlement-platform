package com.ticket.order.mq;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ticket.common.core.trace.TraceIdConstants;
import com.ticket.common.mq.constants.MqTopicConstants;
import com.ticket.common.mq.event.OrderCreateTxEvent;
import com.ticket.common.mq.event.OrderDelayCloseEvent;
import com.ticket.common.mq.trace.TraceIdMqHelper;
import com.ticket.order.config.OrderProperties;
import com.ticket.order.entity.OrderEntity;
import com.ticket.order.service.OrderStateMachineService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.rocketmq.common.message.MessageExt;
import org.apache.rocketmq.spring.annotation.RocketMQMessageListener;
import org.apache.rocketmq.spring.core.RocketMQListener;
import org.apache.rocketmq.spring.core.RocketMQTemplate;
import org.apache.rocketmq.spring.support.RocketMQHeaders;
import org.springframework.messaging.Message;
import org.springframework.messaging.support.MessageBuilder;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.util.Map;

/**
 * Consumer for TOPIC_ORDER_CREATE (AC-4.3):
 * 1. Calls OrderStateMachineService.createOrderFromTxEvent (atomic DB tx: t_order + t_order_item + t_outbox_message + t_mq_consume_log).
 * 2. Publishes 15-minute delayed close message to TOPIC_ORDER_DELAY_CLOSE.
 */
@Slf4j
@Component
@RocketMQMessageListener(
        topic = MqTopicConstants.TOPIC_ORDER_CREATE,
        consumerGroup = MqTopicConstants.CG_ORDER_CREATE,
        consumeThreadNumber = 32,
        consumeThreadMax = 64
)
@RequiredArgsConstructor
public class OrderCreateTxConsumer implements RocketMQListener<MessageExt> {

    private final OrderStateMachineService orderStateMachineService;
    private final RocketMQTemplate rocketMQTemplate;
    private final OrderProperties orderProperties;
    private final ObjectMapper objectMapper;

    @Override
    public void onMessage(MessageExt messageExt) {
        String body = new String(messageExt.getBody(), StandardCharsets.UTF_8);
        OrderCreateTxEvent event;
        try {
            event = objectMapper.readValue(body, OrderCreateTxEvent.class);
        } catch (Exception ex) {
            log.error("Failed to deserialize OrderCreateTxEvent, msgId={}", messageExt.getMsgId(), ex);
            throw new IllegalStateException("Failed to deserialize OrderCreateTxEvent", ex);
        }

        String headerTraceId = messageExt.getProperty(TraceIdConstants.MQ_PROP_TRACE_ID);
        String traceId = (headerTraceId != null && !headerTraceId.isBlank()) ? headerTraceId : event.getTraceId();
        TraceIdMqHelper.runWithTraceId(traceId, () -> consumeEvent(event, messageExt.getMsgId()));
    }

    public void consumeEvent(OrderCreateTxEvent event, String msgId) {
        OrderEntity createdOrder = orderStateMachineService.createOrderFromTxEvent(event, msgId);
        if (createdOrder == null) {
            return;
        }
        sendDelayCloseMessage(createdOrder);
    }

    private void sendDelayCloseMessage(OrderEntity order) {
        String traceId = TraceIdMqHelper.currentTraceIdOrGenerate();
        OrderDelayCloseEvent delayEvent = OrderDelayCloseEvent.builder()
                .orderNo(order.getOrderNo())
                .userId(order.getUserId())
                .eventId(order.getEventId())
                .tierId(order.getTierId())
                .bucketNo(order.getBucketNo())
                .ticketCount(order.getTicketCount())
                .traceId(traceId)
                .build();

        MessageBuilder<OrderDelayCloseEvent> builder = MessageBuilder.withPayload(delayEvent)
                .setHeader(RocketMQHeaders.KEYS, order.getOrderNo());
        Map<String, Object> traceHeaders = TraceIdMqHelper.buildTraceHeaders(traceId);
        traceHeaders.forEach(builder::setHeader);
        Message<OrderDelayCloseEvent> delayMsg = builder.build();

        try {
            rocketMQTemplate.syncSendDelayTimeSeconds(
                    MqTopicConstants.TOPIC_ORDER_DELAY_CLOSE,
                    delayMsg,
                    orderProperties.getDelayCloseSeconds()
            );
            log.info("Scheduled {}s delayed close message for orderNo={}, bucketNo={}",
                    orderProperties.getDelayCloseSeconds(), order.getOrderNo(), order.getBucketNo());
        } catch (Exception ex) {
            // Order is already persisted; the 30s OrderTimeoutScanScheduler guarantees fallback closure.
            log.error("Failed to send TOPIC_ORDER_DELAY_CLOSE for orderNo={}, fallback timeout scanner will cover it",
                    order.getOrderNo(), ex);
        }
    }
}
