package com.ticket.order;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ticket.common.core.enums.OrderItemStatus;
import com.ticket.common.core.enums.OrderStatus;
import com.ticket.common.core.enums.RefundReason;
import com.ticket.common.core.exception.BizException;
import com.ticket.common.core.exception.ErrorCode;
import com.ticket.common.core.id.SnowflakeIdGenerator;
import com.ticket.common.mq.constants.MqTopicConstants;
import com.ticket.common.mq.event.AutoRefundEvent;
import com.ticket.common.mq.event.OrderClosedEvent;
import com.ticket.common.mq.event.OrderCreateTxEvent;
import com.ticket.common.mq.event.OrderIssuedEvent;
import com.ticket.common.mq.event.PaymentSuccessEvent;
import com.ticket.common.mq.event.RefundSuccessEvent;
import com.ticket.common.mq.event.StockDeductDbEvent;
import com.ticket.order.config.OrderExecutorConfig;
import com.ticket.order.config.OrderProperties;
import com.ticket.order.entity.MqConsumeLogEntity;
import com.ticket.order.entity.OrderEntity;
import com.ticket.order.entity.OrderItemEntity;
import com.ticket.order.entity.OutboxMessageEntity;
import com.ticket.order.mapper.MqConsumeLogMapper;
import com.ticket.order.mapper.OrderItemMapper;
import com.ticket.order.mapper.OrderMapper;
import com.ticket.order.mapper.OutboxMessageMapper;
import com.ticket.order.metrics.OrderMetrics;
import com.ticket.order.mq.OrderCreateTxConsumer;
import com.ticket.order.service.HitBucketStore;
import com.ticket.order.service.OrderOutboxService;
import com.ticket.order.service.OrderStateMachineService;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.apache.rocketmq.spring.core.RocketMQTemplate;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.messaging.Message;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class OrderStateMachineServiceTest {

    @Mock
    private OrderMapper orderMapper;
    @Mock
    private OrderItemMapper orderItemMapper;
    @Mock
    private MqConsumeLogMapper mqConsumeLogMapper;
    @Mock
    private OutboxMessageMapper outboxMessageMapper;
    @Mock
    private RocketMQTemplate rocketMQTemplate;
    @Mock
    private StringRedisTemplate stringRedisTemplate;
    @Mock
    private ValueOperations<String, String> valueOperations;

    private ObjectMapper objectMapper;
    private OrderProperties properties;
    private SimpleMeterRegistry meterRegistry;
    private OrderMetrics orderMetrics;
    private ThreadPoolTaskExecutor outboxExecutor;
    private OrderOutboxService outboxService;
    private HitBucketStore hitBucketStore;
    private OrderStateMachineService stateMachineService;
    private OrderCreateTxConsumer orderCreateTxConsumer;

    @BeforeEach
    void setUp() {
        objectMapper = new ObjectMapper();
        properties = new OrderProperties();
        meterRegistry = new SimpleMeterRegistry();
        orderMetrics = new OrderMetrics(meterRegistry);
        outboxExecutor = new OrderExecutorConfig().outboxSendExecutor(properties);
        SnowflakeIdGenerator idGen = new SnowflakeIdGenerator(1, 2);

        outboxService = new OrderOutboxService(
                outboxMessageMapper, rocketMQTemplate, objectMapper, idGen, outboxExecutor, properties, orderMetrics
        );
        hitBucketStore = new HitBucketStore(stringRedisTemplate, properties);
        stateMachineService = new OrderStateMachineService(
                orderMapper,
                orderItemMapper,
                mqConsumeLogMapper,
                outboxService,
                hitBucketStore,
                idGen,
                properties,
                orderMetrics
        );
        orderCreateTxConsumer = new OrderCreateTxConsumer(
                stateMachineService, rocketMQTemplate, properties, objectMapper
        );
        lenient().when(stringRedisTemplate.opsForValue()).thenReturn(valueOperations);
    }

    @AfterEach
    void tearDown() {
        outboxExecutor.shutdown();
    }

    @Test
    void createOrderFromTxEvent_resolvesBorrowedHitBucketWritesOutboxAndSchedules15MinDelayClose() throws Exception {
        // Half-message originally carried startBucket=0, but Redis order:hit_bucket records true borrowed bucket=1!
        when(valueOperations.get(HitBucketStore.hitBucketKey("ORD_BORROW_1"))).thenReturn("1");

        OrderCreateTxEvent event = OrderCreateTxEvent.builder()
                .orderNo("ORD_BORROW_1")
                .idempotencyKey("idem-b1")
                .userId(10001L)
                .eventId(1001L)
                .tierId(2001L)
                .bucketNo(0)
                .ticketCount(2)
                .unitPriceFen(38000L)
                .totalAmountFen(76000L)
                .holders(List.of(
                        OrderCreateTxEvent.OrderHolderSnapshot.builder()
                                .holderId(50001L).realName("张三").idCardHash("hash1").build(),
                        OrderCreateTxEvent.OrderHolderSnapshot.builder()
                                .holderId(50002L).realName("李四").idCardHash("hash2").build()
                ))
                .traceId("trace_create_1")
                .createdAtEpochMs(System.currentTimeMillis())
                .build();

        orderCreateTxConsumer.consumeEvent(event, "MSG_001");

        ArgumentCaptor<OrderEntity> orderCaptor = ArgumentCaptor.forClass(OrderEntity.class);
        verify(orderMapper).insert(orderCaptor.capture());
        OrderEntity insertedOrder = orderCaptor.getValue();
        assertThat(insertedOrder.getOrderNo()).isEqualTo("ORD_BORROW_1");
        assertThat(insertedOrder.getBucketNo()).isEqualTo(1);
        assertThat(insertedOrder.getStatus()).isEqualTo(OrderStatus.UNPAID.getCode());
        assertThat(insertedOrder.getExpireTime()).isAfter(LocalDateTime.now().plusMinutes(14));

        verify(orderItemMapper, times(2)).insert(any(OrderItemEntity.class));
        verify(mqConsumeLogMapper).insert(any(MqConsumeLogEntity.class));

        ArgumentCaptor<OutboxMessageEntity> outboxCaptor = ArgumentCaptor.forClass(OutboxMessageEntity.class);
        verify(outboxMessageMapper).insert(outboxCaptor.capture());
        OutboxMessageEntity outbox = outboxCaptor.getValue();
        assertThat(outbox.getTopic()).isEqualTo(MqTopicConstants.TOPIC_STOCK_DEDUCT_DB);
        StockDeductDbEvent stockEvent = objectMapper.readValue(outbox.getPayload(), StockDeductDbEvent.class);
        assertThat(stockEvent.getBucketNo()).isEqualTo(1);
        assertThat(stockEvent.getTicketCount()).isEqualTo(2);

        verify(rocketMQTemplate).syncSendDelayTimeSeconds(
                eq(MqTopicConstants.TOPIC_ORDER_DELAY_CLOSE),
                any(Message.class),
                eq(900L)
        );
    }

    @Test
    void createOrderFromTxEvent_duplicateConsume_idempotentSkip() {
        when(mqConsumeLogMapper.insert(any(MqConsumeLogEntity.class)))
                .thenThrow(new DuplicateKeyException("uk_group_idem"));

        OrderCreateTxEvent event = OrderCreateTxEvent.builder()
                .orderNo("ORD_DUP_1").userId(10001L).eventId(1001L).tierId(2001L).bucketNo(0).ticketCount(1).build();

        orderCreateTxConsumer.consumeEvent(event, "MSG_DUP");

        verify(orderMapper, never()).insert(any(OrderEntity.class));
        verify(outboxMessageMapper, never()).insert(any(OutboxMessageEntity.class));
        verify(rocketMQTemplate, never()).syncSendDelayTimeSeconds(anyString(), any(Message.class), anyLong());
    }

    @Test
    void closeOrCancelOrder_timeoutCloseCasSuccess_writesOrderClosedOutbox() throws Exception {
        OrderEntity unpaidOrder = OrderEntity.builder()
                .orderNo("ORD_CLOSE_1")
                .userId(10001L)
                .eventId(1001L)
                .tierId(2001L)
                .bucketNo(7)
                .ticketCount(2)
                .status(OrderStatus.UNPAID.getCode())
                .build();
        when(orderMapper.selectByOrderNo("ORD_CLOSE_1")).thenReturn(unpaidOrder);
        when(orderMapper.casCloseOrCancel(eq("ORD_CLOSE_1"), eq(OrderStatus.CLOSED.getCode()), any()))
                .thenReturn(1);
        when(valueOperations.get(HitBucketStore.idempotencyKey("ORD_CLOSE_1"))).thenReturn("idem-orig-1");

        boolean closed = stateMachineService.closeOrCancelOrder(
                "ORD_CLOSE_1", OrderStatus.CLOSED, OrderStateMachineService.CLOSE_REASON_TIMEOUT, null);

        assertThat(closed).isTrue();
        ArgumentCaptor<OutboxMessageEntity> outboxCaptor = ArgumentCaptor.forClass(OutboxMessageEntity.class);
        verify(outboxMessageMapper).insert(outboxCaptor.capture());
        OutboxMessageEntity outbox = outboxCaptor.getValue();
        assertThat(outbox.getTopic()).isEqualTo(MqTopicConstants.TOPIC_ORDER_CLOSED);

        OrderClosedEvent closedEvent = objectMapper.readValue(outbox.getPayload(), OrderClosedEvent.class);
        assertThat(closedEvent.getOrderNo()).isEqualTo("ORD_CLOSE_1");
        assertThat(closedEvent.getIdempotencyKey()).isEqualTo("idem-orig-1");
        assertThat(closedEvent.getBucketNo()).isEqualTo(7);
        assertThat(closedEvent.getCloseReason()).isEqualTo("TIMEOUT_CLOSE");
    }

    @Test
    void handlePaymentSuccess_unpaidOrder_transitionsPaidToIssuedAndWritesOrderIssuedOutbox() throws Exception {
        OrderEntity unpaidOrder = OrderEntity.builder()
                .orderNo("ORD_PAY_1")
                .userId(10001L)
                .eventId(1001L)
                .tierId(2001L)
                .bucketNo(3)
                .ticketCount(2)
                .totalAmountFen(76000L)
                .status(OrderStatus.UNPAID.getCode())
                .build();
        when(orderMapper.selectByOrderNo("ORD_PAY_1")).thenReturn(unpaidOrder);
        when(orderMapper.casMarkPaid(eq("ORD_PAY_1"), any())).thenReturn(1);
        when(orderItemMapper.selectByOrderNo("ORD_PAY_1")).thenReturn(List.of(
                OrderItemEntity.builder().id(1L).orderNo("ORD_PAY_1").holderId(50001L).holderName("张三").build(),
                OrderItemEntity.builder().id(2L).orderNo("ORD_PAY_1").holderId(50002L).holderName("李四").build()
        ));
        when(orderMapper.casMarkIssued("ORD_PAY_1")).thenReturn(1);

        PaymentSuccessEvent payEvent = PaymentSuccessEvent.builder()
                .payNo("PAY_001")
                .orderNo("ORD_PAY_1")
                .userId(10001L)
                .channelTradeNo("CH_001")
                .amountFen(76000L)
                .paidAtEpochMs(System.currentTimeMillis())
                .traceId("trace_pay_1")
                .build();

        stateMachineService.handlePaymentSuccess(payEvent, "MSG_PAY_1");

        verify(orderItemMapper, times(2))
                .updateTicketCodeAndStatus(anyLong(), anyString(), eq(OrderItemStatus.ISSUED.getCode()));
        verify(orderMapper).casMarkIssued("ORD_PAY_1");

        ArgumentCaptor<OutboxMessageEntity> outboxCaptor = ArgumentCaptor.forClass(OutboxMessageEntity.class);
        verify(outboxMessageMapper).insert(outboxCaptor.capture());
        assertThat(outboxCaptor.getValue().getTopic()).isEqualTo(MqTopicConstants.TOPIC_ORDER_ISSUED);
        OrderIssuedEvent issuedEvent = objectMapper.readValue(outboxCaptor.getValue().getPayload(), OrderIssuedEvent.class);
        assertThat(issuedEvent.getTicketCodes()).hasSize(2);
        assertThat(issuedEvent.getTicketCodes()).allSatisfy(code -> assertThat(code).startsWith("TCK-"));
    }

    @Test
    void handlePaymentSuccess_closedOrderLatePayConflict_routesToRefundPendingAndAutoRefund_thenRefundSuccessClosesToRefunded() throws Exception {
        // Phase 1: Order is already CLOSED(50), delayed TOPIC_PAYMENT_SUCCESS arrives!
        OrderEntity closedOrder = OrderEntity.builder()
                .orderNo("ORD_CONFLICT_1")
                .userId(10001L)
                .eventId(1001L)
                .tierId(2001L)
                .bucketNo(5)
                .ticketCount(1)
                .totalAmountFen(38000L)
                .status(OrderStatus.CLOSED.getCode())
                .conflictFlag(0)
                .build();
        when(orderMapper.selectByOrderNo("ORD_CONFLICT_1")).thenReturn(closedOrder);
        when(orderMapper.casMarkPaid(eq("ORD_CONFLICT_1"), any())).thenReturn(0);
        when(orderMapper.casConflictToRefundPending(eq("ORD_CONFLICT_1"), any())).thenReturn(1);

        PaymentSuccessEvent latePayEvent = PaymentSuccessEvent.builder()
                .payNo("PAY_LATE_1")
                .orderNo("ORD_CONFLICT_1")
                .userId(10001L)
                .channelTradeNo("CH_LATE_1")
                .amountFen(38000L)
                .paidAtEpochMs(System.currentTimeMillis())
                .traceId("trace_late_1")
                .build();

        stateMachineService.handlePaymentSuccess(latePayEvent, "MSG_LATE_1");

        // MUST NEVER revive to ISSUED or issue tickets!
        verify(orderMapper, never()).casMarkIssued(anyString());
        verify(orderItemMapper, never()).updateTicketCodeAndStatus(anyLong(), anyString(), anyInt());

        // MUST CAS to REFUND_PENDING(60) with conflict_flag=1 + emit TOPIC_AUTO_REFUND + increment conflict metric
        verify(orderMapper).casConflictToRefundPending(eq("ORD_CONFLICT_1"), any());
        assertThat(meterRegistry.counter(OrderMetrics.METRIC_PAYMENT_CONFLICT_REFUND).count()).isEqualTo(1.0);

        ArgumentCaptor<OutboxMessageEntity> outboxCaptor = ArgumentCaptor.forClass(OutboxMessageEntity.class);
        verify(outboxMessageMapper).insert(outboxCaptor.capture());
        assertThat(outboxCaptor.getValue().getTopic()).isEqualTo(MqTopicConstants.TOPIC_AUTO_REFUND);
        AutoRefundEvent autoRefundEvent = objectMapper.readValue(outboxCaptor.getValue().getPayload(), AutoRefundEvent.class);
        assertThat(autoRefundEvent.getOrderNo()).isEqualTo("ORD_CONFLICT_1");
        assertThat(autoRefundEvent.getPayNo()).isEqualTo("PAY_LATE_1");
        assertThat(autoRefundEvent.getRefundAmountFen()).isEqualTo(38000L);
        assertThat(autoRefundEvent.getRefundReason()).isEqualTo(RefundReason.LATE_PAY_CONFLICT.name());

        // Phase 2: TOPIC_REFUND_SUCCESS arrives -> transitions REFUND_PENDING(60) -> REFUNDED(70) and voids items
        OrderEntity refundPendingOrder = OrderEntity.builder()
                .orderNo("ORD_CONFLICT_1")
                .userId(10001L)
                .status(OrderStatus.REFUND_PENDING.getCode())
                .conflictFlag(1)
                .build();
        when(orderMapper.selectByOrderNo("ORD_CONFLICT_1")).thenReturn(refundPendingOrder);
        when(orderMapper.casMarkRefundedFromPending("ORD_CONFLICT_1")).thenReturn(1);

        RefundSuccessEvent refundSuccessEvent = RefundSuccessEvent.builder()
                .refundNo("REF_001")
                .payNo("PAY_LATE_1")
                .orderNo("ORD_CONFLICT_1")
                .userId(10001L)
                .refundAmountFen(38000L)
                .refundReason(RefundReason.LATE_PAY_CONFLICT.name())
                .channelRefundNo("CH_REF_001")
                .refundedAtEpochMs(System.currentTimeMillis())
                .traceId("trace_ref_1")
                .build();

        stateMachineService.handleRefundSuccess(refundSuccessEvent, "MSG_REF_1");

        verify(orderMapper).casMarkRefundedFromPending("ORD_CONFLICT_1");
        verify(orderItemMapper).updateStatusByOrderNo("ORD_CONFLICT_1", OrderItemStatus.VOIDED.getCode());
    }

    @Test
    void handleRefundSuccess_unilateralReversalDirectlyClosesClosedOrderToRefundedWithConflictFlag() {
        // Gate-1 closure: CLOSED(50) -> REFUNDED(70) directly on TOPIC_REFUND_SUCCESS (RECONCILE_FIX / unilateral reversal)
        OrderEntity closedOrder = OrderEntity.builder()
                .orderNo("ORD_UNILATERAL_1")
                .userId(10001L)
                .status(OrderStatus.CLOSED.getCode())
                .conflictFlag(0)
                .build();
        when(orderMapper.selectByOrderNo("ORD_UNILATERAL_1")).thenReturn(closedOrder);
        when(orderMapper.casMarkRefundedFromClosedOrCancelled("ORD_UNILATERAL_1")).thenReturn(1);

        RefundSuccessEvent refundSuccessEvent = RefundSuccessEvent.builder()
                .refundNo("REF_UNI_1")
                .payNo("PAY_UNI_1")
                .orderNo("ORD_UNILATERAL_1")
                .userId(10001L)
                .refundAmountFen(38000L)
                .refundReason(RefundReason.RECONCILE_FIX.name())
                .traceId("trace_uni_1")
                .build();

        stateMachineService.handleRefundSuccess(refundSuccessEvent, "MSG_UNI_1");

        verify(orderMapper).casMarkRefundedFromClosedOrCancelled("ORD_UNILATERAL_1");
        verify(orderItemMapper).updateStatusByOrderNo("ORD_UNILATERAL_1", OrderItemStatus.VOIDED.getCode());
    }

    @Test
    void getOrderDetail_wrongUser_throwsForbidden() {
        when(orderMapper.selectByOrderNo("ORD_OWN_1")).thenReturn(
                OrderEntity.builder().orderNo("ORD_OWN_1").userId(10001L).status(OrderStatus.UNPAID.getCode()).build()
        );

        assertThatThrownBy(() -> stateMachineService.getOrderDetail("ORD_OWN_1", 99999L))
                .isInstanceOf(BizException.class)
                .extracting(ex -> ((BizException) ex).getErrorCode())
                .isEqualTo(ErrorCode.FORBIDDEN);
    }
}
