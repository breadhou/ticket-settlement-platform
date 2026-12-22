package com.ticket.inventory.mq;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ticket.common.mq.constants.MqTopicConstants;
import com.ticket.common.mq.event.OrderIssuedEvent;
import com.ticket.common.mq.trace.TraceIdMqHelper;
import com.ticket.inventory.service.StockCommandService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.rocketmq.common.message.MessageExt;
import org.apache.rocketmq.spring.annotation.RocketMQMessageListener;
import org.apache.rocketmq.spring.core.RocketMQListener;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;

@Slf4j
@Component
@RequiredArgsConstructor
@RocketMQMessageListener(
        topic = MqTopicConstants.TOPIC_ORDER_ISSUED,
        consumerGroup = MqTopicConstants.CG_INVENTORY_ORDER_ISSUED,
        consumeThreadNumber = 32,
        consumeThreadMax = 64)
public class OrderIssuedInventoryConsumer implements RocketMQListener<MessageExt> {

    private final StockCommandService stockCommandService;
    private final ObjectMapper objectMapper;

    @Override
    public void onMessage(MessageExt message) {
        if (message == null || message.getBody() == null) {
            return;
        }
        try {
            String body = new String(message.getBody(), StandardCharsets.UTF_8);
            OrderIssuedEvent event = objectMapper.readValue(body, OrderIssuedEvent.class);
            String traceId = TraceIdMqHelper.extractTraceId(message.getProperties(), event.getTraceId());
            TraceIdMqHelper.runWithTraceId(traceId, () ->
                    stockCommandService.handleOrderIssued(event, message.getMsgId()));
        } catch (Exception ex) {
            log.error("Failed to consume TOPIC_ORDER_ISSUED msgId={}", message.getMsgId(), ex);
            throw new IllegalStateException("Order issued inventory consumption error", ex);
        }
    }
}
