package com.ticket.inventory.mq;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ticket.common.mq.constants.MqTopicConstants;
import com.ticket.common.mq.event.CacheInvalidateEvent;
import com.ticket.common.mq.trace.TraceIdMqHelper;
import com.ticket.inventory.service.EventCacheService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.rocketmq.common.message.MessageExt;
import org.apache.rocketmq.spring.annotation.MessageModel;
import org.apache.rocketmq.spring.annotation.RocketMQMessageListener;
import org.apache.rocketmq.spring.core.RocketMQListener;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;

@Slf4j
@Component
@RequiredArgsConstructor
@RocketMQMessageListener(
        topic = MqTopicConstants.TOPIC_CACHE_INVALIDATE,
        consumerGroup = MqTopicConstants.CG_INVENTORY_CACHE_INVALIDATE,
        messageModel = MessageModel.BROADCASTING)
public class CacheInvalidateBroadcastConsumer implements RocketMQListener<MessageExt> {

    private final EventCacheService eventCacheService;
    private final ObjectMapper objectMapper;

    @Override
    public void onMessage(MessageExt message) {
        if (message == null || message.getBody() == null) {
            return;
        }
        try {
            String body = new String(message.getBody(), StandardCharsets.UTF_8);
            CacheInvalidateEvent event = objectMapper.readValue(body, CacheInvalidateEvent.class);
            String traceId = TraceIdMqHelper.extractTraceId(message.getProperties(), event.getTraceId());
            TraceIdMqHelper.runWithTraceId(traceId, () -> {
                log.info("Received broadcast cache invalidation: eventId={}, reason={}, msgId={}",
                        event.getEventId(), event.getReason(), message.getMsgId());
                eventCacheService.evictLocalCache(event.getEventId());
            });
        } catch (Exception ex) {
            log.error("Failed to consume cache invalidation message msgId={}", message.getMsgId(), ex);
            throw new IllegalStateException("Cache invalidation consumption error", ex);
        }
    }
}
