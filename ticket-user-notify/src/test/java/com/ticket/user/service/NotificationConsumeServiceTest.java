package com.ticket.user.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ticket.common.core.trace.TraceIdConstants;
import com.ticket.common.mq.constants.MqTopicConstants;
import com.ticket.common.mq.event.OrderIssuedEvent;
import com.ticket.common.mq.event.RefundSuccessEvent;
import com.ticket.user.entity.MqConsumeLogEntity;
import com.ticket.user.mapper.MqConsumeLogMapper;
import com.ticket.user.mq.OrderIssuedNotifyConsumer;
import com.ticket.user.mq.RefundSuccessNotifyConsumer;
import org.apache.rocketmq.common.message.MessageExt;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.slf4j.MDC;
import org.springframework.dao.DuplicateKeyException;

import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class NotificationConsumeServiceTest {

    @Mock
    private MqConsumeLogMapper consumeLogMapper;

    @Mock
    private NotificationDispatcher dispatcher;

    private NotificationConsumeService consumeService;
    private final ObjectMapper objectMapper = new ObjectMapper();

    @BeforeEach
    void setUp() {
        consumeService = new NotificationConsumeService(consumeLogMapper, dispatcher);
    }

    @Test
    void duplicateOrderIssuedMessageIsProcessedOnlyOnce() {
        OrderIssuedEvent event = OrderIssuedEvent.builder()
                .orderNo("ORD10001")
                .userId(10001L)
                .eventId(1001L)
                .tierId(2001L)
                .bucketNo(3)
                .ticketCount(2)
                .ticketCodes(List.of("TCK-1", "TCK-2"))
                .traceId("trace1234567890abcdef1234567890")
                .build();

        when(consumeLogMapper.insert(any(MqConsumeLogEntity.class)))
                .thenReturn(1)
                .thenThrow(new DuplicateKeyException("uk_group_idem"));

        assertTrue(consumeService.handleOrderIssued(event, "MSG-1"));
        assertFalse(consumeService.handleOrderIssued(event, "MSG-1"));

        ArgumentCaptor<MqConsumeLogEntity> captor = ArgumentCaptor.forClass(MqConsumeLogEntity.class);
        verify(consumeLogMapper, times(2)).insert(captor.capture());
        assertEquals(MqTopicConstants.CG_USER_ORDER_ISSUED, captor.getValue().getConsumerGroup());
        assertEquals("ORDER_ISSUED:ORD10001", captor.getValue().getIdempotentKey());

        verify(dispatcher, times(1)).sendOrderIssuedNotification(event);
    }

    @Test
    void duplicateRefundSuccessMessageIsProcessedOnlyOnce() {
        RefundSuccessEvent event = RefundSuccessEvent.builder()
                .refundNo("REF10001")
                .payNo("PAY10001")
                .orderNo("ORD10001")
                .userId(10001L)
                .refundAmountFen(76000L)
                .refundReason("LATE_PAY_CONFLICT")
                .channelRefundNo("CHREF-1")
                .traceId("traceabcdef1234567890abcdef1234")
                .build();

        when(consumeLogMapper.insert(any(MqConsumeLogEntity.class)))
                .thenReturn(1)
                .thenThrow(new DuplicateKeyException("uk_group_idem"));

        assertTrue(consumeService.handleRefundSuccess(event, "MSG-R1"));
        assertFalse(consumeService.handleRefundSuccess(event, "MSG-R1"));

        ArgumentCaptor<MqConsumeLogEntity> captor = ArgumentCaptor.forClass(MqConsumeLogEntity.class);
        verify(consumeLogMapper, times(2)).insert(captor.capture());
        assertEquals(MqTopicConstants.CG_USER_REFUND_SUCCESS, captor.getValue().getConsumerGroup());
        assertEquals("REFUND_SUCCESS:ORD10001", captor.getValue().getIdempotentKey());

        verify(dispatcher, times(1)).sendRefundSuccessNotification(event);
    }

    @Test
    void mqListenersRestoreAndCleanupTraceIdInMdc() throws Exception {
        String expectedTrace = "mqtrace0123456789abcdef01234567";
        OrderIssuedEvent issuedEvent = OrderIssuedEvent.builder()
                .orderNo("ORD999")
                .userId(10001L)
                .traceId(expectedTrace)
                .build();
        MessageExt msg = new MessageExt();
        msg.setMsgId("MSG-TRACE-1");
        msg.setBody(objectMapper.writeValueAsBytes(issuedEvent));

        when(consumeLogMapper.insert(any(MqConsumeLogEntity.class))).thenReturn(1);
        doAnswer(inv -> {
            assertEquals(expectedTrace, MDC.get(TraceIdConstants.MDC_TRACE_ID));
            return null;
        }).when(dispatcher).sendOrderIssuedNotification(any());

        OrderIssuedNotifyConsumer issuedConsumer = new OrderIssuedNotifyConsumer(objectMapper, consumeService);
        issuedConsumer.onMessage(msg);
        assertNull(MDC.get(TraceIdConstants.MDC_TRACE_ID));

        RefundSuccessEvent refundEvent = RefundSuccessEvent.builder()
                .orderNo("ORD999")
                .refundNo("REF999")
                .userId(10001L)
                .build();
        MessageExt refundMsg = new MessageExt();
        refundMsg.setMsgId("MSG-TRACE-2");
        refundMsg.putUserProperty(TraceIdConstants.MQ_PROP_TRACE_ID, expectedTrace);
        refundMsg.setBody(new String(objectMapper.writeValueAsBytes(refundEvent), StandardCharsets.UTF_8)
                .getBytes(StandardCharsets.UTF_8));
        doAnswer(inv -> {
            assertEquals(expectedTrace, MDC.get(TraceIdConstants.MDC_TRACE_ID));
            return null;
        }).when(dispatcher).sendRefundSuccessNotification(any());

        RefundSuccessNotifyConsumer refundConsumer = new RefundSuccessNotifyConsumer(objectMapper, consumeService);
        refundConsumer.onMessage(refundMsg);
        assertNull(MDC.get(TraceIdConstants.MDC_TRACE_ID));
    }
}
