package com.ticket.common.mq;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ticket.common.core.enums.OutboxStatus;
import com.ticket.common.core.trace.TraceIdConstants;
import com.ticket.common.mq.constants.MqTopicConstants;
import com.ticket.common.mq.event.AutoRefundEvent;
import com.ticket.common.mq.event.OrderCreateTxEvent;
import com.ticket.common.mq.event.RefundSuccessEvent;
import com.ticket.common.mq.outbox.OutboxMessageDTO;
import com.ticket.common.mq.trace.TraceIdMqHelper;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class MqContractAndTraceTest {

    @Test
    void shouldSerializeAndDeserializeEventPayloadsAndOutbox() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        OrderCreateTxEvent event = OrderCreateTxEvent.builder()
                .orderNo("ORD10001")
                .idempotencyKey("idem-1")
                .userId(10001L)
                .eventId(1001L)
                .tierId(2001L)
                .bucketNo(5)
                .ticketCount(2)
                .unitPriceFen(38_000L)
                .totalAmountFen(76_000L)
                .holders(List.of(OrderCreateTxEvent.OrderHolderSnapshot.builder()
                        .holderId(50001L)
                        .realName("张三")
                        .idCardHash("hash123")
                        .build()))
                .traceId("trace-abc")
                .createdAtEpochMs(System.currentTimeMillis())
                .build();

        String json = mapper.writeValueAsString(event);
        OrderCreateTxEvent restored = mapper.readValue(json, OrderCreateTxEvent.class);
        assertEquals("ORD10001", restored.getOrderNo());
        assertEquals(76_000L, restored.getTotalAmountFen());
        assertEquals(1, restored.getHolders().size());

        OutboxMessageDTO outbox = OutboxMessageDTO.createPending(
                "msg-1", "AUTO_REFUND", "ORD10001", MqTopicConstants.TOPIC_AUTO_REFUND, "", json, "trace-abc");
        assertEquals(OutboxStatus.PENDING.getCode(), outbox.getStatus());
        assertEquals(0, outbox.getRetryCount());
        assertNotNull(OutboxMessageDTO.computeNextRetryTime(3));

        AutoRefundEvent refund = AutoRefundEvent.builder()
                .orderNo("ORD10001").refundAmountFen(76_000L).refundReason("LATE_PAY_CONFLICT").traceId("trace-abc").build();
        assertEquals("LATE_PAY_CONFLICT", refund.getRefundReason());

        assertEquals("TOPIC_REFUND_SUCCESS", MqTopicConstants.TOPIC_REFUND_SUCCESS);
        assertEquals("cg-order-refund-success", MqTopicConstants.CG_ORDER_REFUND_SUCCESS);
        assertEquals("cg-user-refund-success", MqTopicConstants.CG_USER_REFUND_SUCCESS);

        RefundSuccessEvent refundSuccess = RefundSuccessEvent.builder()
                .refundNo("REF10001")
                .payNo("PAY10001")
                .orderNo("ORD10001")
                .userId(10001L)
                .refundAmountFen(76_000L)
                .refundReason("LATE_PAY_CONFLICT")
                .channelRefundNo("CHREF10001")
                .refundedAtEpochMs(1734567890123L)
                .traceId("trace-abc")
                .build();
        String refundJson = mapper.writeValueAsString(refundSuccess);
        RefundSuccessEvent restoredRefund = mapper.readValue(refundJson, RefundSuccessEvent.class);
        assertEquals("REF10001", restoredRefund.getRefundNo());
        assertEquals("CHREF10001", restoredRefund.getChannelRefundNo());
        assertEquals(76_000L, restoredRefund.getRefundAmountFen());
    }

    @Test
    void shouldRestoreAndCleanTraceIdInMdc() {
        MDC.clear();
        Map<String, Object> headers = TraceIdMqHelper.buildTraceHeaders("trace-xyz");
        assertEquals("trace-xyz", TraceIdMqHelper.extractTraceId(headers, null));

        String observed = TraceIdMqHelper.supplyWithTraceId("trace-xyz",
                () -> MDC.get(TraceIdConstants.MDC_TRACE_ID));
        assertEquals("trace-xyz", observed);
        assertNull(MDC.get(TraceIdConstants.MDC_TRACE_ID));
    }
}
