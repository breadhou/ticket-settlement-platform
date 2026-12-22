package com.ticket.inventory.mq;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ticket.common.core.trace.TraceIdConstants;
import com.ticket.common.mq.event.CacheInvalidateEvent;
import com.ticket.inventory.service.EventCacheService;
import org.apache.rocketmq.common.message.MessageExt;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.slf4j.MDC;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class CacheInvalidateBroadcastConsumerTest {

    @Mock
    private EventCacheService eventCacheService;

    @Test
    void evictsLocalCacheAndRestoresMdcTraceId() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        String expectedTrace = "invtrace0123456789abcdef01234567";
        CacheInvalidateEvent event = CacheInvalidateEvent.builder()
                .eventId(1001L)
                .reason("EVENT_UPDATED")
                .traceId(expectedTrace)
                .timestamp(System.currentTimeMillis())
                .build();
        MessageExt msg = new MessageExt();
        msg.setMsgId("MSG-CI-1");
        msg.setBody(mapper.writeValueAsBytes(event));

        doAnswer(inv -> {
            assertEquals(expectedTrace, MDC.get(TraceIdConstants.MDC_TRACE_ID));
            return null;
        }).when(eventCacheService).evictLocalCache(1001L);

        CacheInvalidateBroadcastConsumer consumer = new CacheInvalidateBroadcastConsumer(eventCacheService, mapper);
        consumer.onMessage(msg);

        verify(eventCacheService, times(1)).evictLocalCache(1001L);
        assertNull(MDC.get(TraceIdConstants.MDC_TRACE_ID));
    }
}
