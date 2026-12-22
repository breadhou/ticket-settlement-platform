package com.ticket.order;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ticket.common.api.client.InventoryFeignClient;
import com.ticket.common.core.exception.ErrorCode;
import com.ticket.common.mq.event.OrderCreateTxEvent;
import com.ticket.common.redis.lua.BucketDeductResult;
import com.ticket.common.redis.lua.TicketRedisLuaExecutor;
import com.ticket.order.config.OrderProperties;
import com.ticket.order.dto.GrabTxContext;
import com.ticket.order.entity.OrderEntity;
import com.ticket.order.mapper.OrderMapper;
import com.ticket.order.metrics.OrderMetrics;
import com.ticket.order.mq.OrderCreateTransactionListener;
import com.ticket.order.service.HitBucketStore;
import com.ticket.order.service.OrderLocalCacheService;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.apache.rocketmq.spring.core.RocketMQLocalTransactionState;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.messaging.Message;
import org.springframework.messaging.support.MessageBuilder;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class OrderCreateTransactionListenerTest {

    @Mock
    private TicketRedisLuaExecutor ticketRedisLuaExecutor;
    @Mock
    private StringRedisTemplate stringRedisTemplate;
    @Mock
    private ValueOperations<String, String> valueOperations;
    @Mock
    private InventoryFeignClient inventoryFeignClient;
    @Mock
    private OrderMapper orderMapper;

    private ObjectMapper objectMapper;
    private OrderProperties properties;
    private SimpleMeterRegistry meterRegistry;
    private OrderCreateTransactionListener listener;

    @BeforeEach
    void setUp() {
        objectMapper = new ObjectMapper();
        properties = new OrderProperties();
        meterRegistry = new SimpleMeterRegistry();
        HitBucketStore hitBucketStore = new HitBucketStore(stringRedisTemplate, properties);
        OrderLocalCacheService localCacheService = new OrderLocalCacheService(inventoryFeignClient, stringRedisTemplate, properties);
        OrderMetrics orderMetrics = new OrderMetrics(meterRegistry);

        listener = new OrderCreateTransactionListener(
                ticketRedisLuaExecutor,
                hitBucketStore,
                localCacheService,
                inventoryFeignClient,
                orderMapper,
                properties,
                orderMetrics,
                objectMapper
        );
        lenient().when(stringRedisTemplate.opsForValue()).thenReturn(valueOperations);
    }

    @Test
    void executeLocalTransaction_directHit_commitsWithoutWritingHitBucketToRedis() {
        GrabTxContext ctx = GrabTxContext.builder()
                .eventId(1001L)
                .tierId(2001L)
                .userId(10001L)
                .orderNo("ORD_DIRECT_HIT")
                .idempotencyKey("idem-dh")
                .ticketCount(1)
                .startBucket(4)
                .bucketCount(16)
                .mergedMode(false)
                .traceId("trace_dh")
                .build();
        when(ticketRedisLuaExecutor.deductBucketStock(2001L, 4, "ORD_DIRECT_HIT", 1, 10001L, 86400L))
                .thenReturn(BucketDeductResult.SUCCESS);

        RocketMQLocalTransactionState state = listener.executeLocalTransaction(MessageBuilder.withPayload("x").build(), ctx);

        assertThat(state).isEqualTo(RocketMQLocalTransactionState.COMMIT);
        assertThat(ctx.getHitBucket()).isEqualTo(4);
        verify(valueOperations, never()).set(anyString(), anyString(), any());
    }

    @Test
    void executeLocalTransaction_notWarmedUp_releasesUserLimitAndRollbacks() {
        GrabTxContext ctx = GrabTxContext.builder()
                .eventId(1001L)
                .tierId(2001L)
                .userId(10001L)
                .orderNo("ORD_NOT_WARM")
                .idempotencyKey("idem-nw")
                .ticketCount(1)
                .startBucket(3)
                .bucketCount(16)
                .mergedMode(false)
                .traceId("trace_nw")
                .build();
        when(ticketRedisLuaExecutor.deductBucketStock(2001L, 3, "ORD_NOT_WARM", 1, 10001L, 86400L))
                .thenReturn(BucketDeductResult.NOT_WARMED_UP);

        RocketMQLocalTransactionState state = listener.executeLocalTransaction(MessageBuilder.withPayload("x").build(), ctx);

        assertThat(state).isEqualTo(RocketMQLocalTransactionState.ROLLBACK);
        assertThat(ctx.getFailureErrorCode()).isEqualTo(ErrorCode.STOCK_NOT_WARMED_UP);
        verify(ticketRedisLuaExecutor).releaseUserLimit(1001L, 10001L, "idem-nw");
    }

    @Test
    void checkLocalTransaction_hitBucketReservationExists_commits() throws Exception {
        OrderCreateTxEvent event = OrderCreateTxEvent.builder()
                .orderNo("ORD_CHECK_1")
                .idempotencyKey("idem-c1")
                .userId(10001L)
                .eventId(1001L)
                .tierId(2001L)
                .bucketNo(0)
                .ticketCount(1)
                .traceId("trace_c1")
                .build();
        byte[] payload = objectMapper.writeValueAsString(event).getBytes(StandardCharsets.UTF_8);
        Message<byte[]> msg = MessageBuilder.withPayload(payload).build();

        when(valueOperations.get(HitBucketStore.hitBucketKey("ORD_CHECK_1"))).thenReturn("1");
        when(ticketRedisLuaExecutor.hasReservation(2001L, 1, "ORD_CHECK_1")).thenReturn(true);

        RocketMQLocalTransactionState state = listener.checkLocalTransaction(msg);

        assertThat(state).isEqualTo(RocketMQLocalTransactionState.COMMIT);
    }

    @Test
    void checkLocalTransaction_neighborBucketProbeFindsReservation_commitsAndPersistsHitBucket() {
        OrderCreateTxEvent event = OrderCreateTxEvent.builder()
                .orderNo("ORD_CHECK_2")
                .idempotencyKey("idem-c2")
                .userId(10001L)
                .eventId(1001L)
                .tierId(2001L)
                .bucketNo(5)
                .ticketCount(1)
                .traceId("trace_c2")
                .build();
        Message<OrderCreateTxEvent> msg = MessageBuilder.withPayload(event).build();

        when(valueOperations.get(HitBucketStore.hitBucketKey("ORD_CHECK_2"))).thenReturn(null);
        when(ticketRedisLuaExecutor.hasReservation(2001L, 5, "ORD_CHECK_2")).thenReturn(false);
        when(ticketRedisLuaExecutor.hasReservation(2001L, 6, "ORD_CHECK_2")).thenReturn(true);

        RocketMQLocalTransactionState state = listener.checkLocalTransaction(msg);

        assertThat(state).isEqualTo(RocketMQLocalTransactionState.COMMIT);
        verify(valueOperations).set(eq(HitBucketStore.hitBucketKey("ORD_CHECK_2")), eq("6"), any());
    }

    @Test
    void checkLocalTransaction_directHitWithoutHitBucketKey_commitsViaStartBucketProbe() {
        OrderCreateTxEvent event = OrderCreateTxEvent.builder()
                .orderNo("ORD_CHECK_DIRECT")
                .idempotencyKey("idem-cd")
                .userId(10001L)
                .eventId(1001L)
                .tierId(2001L)
                .bucketNo(5)
                .ticketCount(1)
                .traceId("trace_cd")
                .build();
        Message<OrderCreateTxEvent> msg = MessageBuilder.withPayload(event).build();

        when(valueOperations.get(HitBucketStore.hitBucketKey("ORD_CHECK_DIRECT"))).thenReturn(null);
        when(ticketRedisLuaExecutor.hasReservation(2001L, 5, "ORD_CHECK_DIRECT")).thenReturn(true);

        RocketMQLocalTransactionState state = listener.checkLocalTransaction(msg);

        assertThat(state).isEqualTo(RocketMQLocalTransactionState.COMMIT);
        verify(valueOperations, never()).set(anyString(), anyString(), any());
    }

    @Test
    void checkLocalTransaction_noReservationButOrderExistsInDb_commits() {
        OrderCreateTxEvent event = OrderCreateTxEvent.builder()
                .orderNo("ORD_CHECK_DB")
                .idempotencyKey("idem-db")
                .userId(10001L)
                .eventId(1001L)
                .tierId(2001L)
                .bucketNo(2)
                .ticketCount(1)
                .traceId("trace_db")
                .build();
        Message<OrderCreateTxEvent> msg = MessageBuilder.withPayload(event).build();

        when(valueOperations.get(HitBucketStore.hitBucketKey("ORD_CHECK_DB"))).thenReturn(null);
        when(ticketRedisLuaExecutor.hasReservation(eq(2001L), anyInt(), eq("ORD_CHECK_DB"))).thenReturn(false);
        when(orderMapper.selectByOrderNo("ORD_CHECK_DB")).thenReturn(OrderEntity.builder().orderNo("ORD_CHECK_DB").build());

        RocketMQLocalTransactionState state = listener.checkLocalTransaction(msg);

        assertThat(state).isEqualTo(RocketMQLocalTransactionState.COMMIT);
    }

    @Test
    void checkLocalTransaction_noReservationAnywhere_releasesLimitAndRollbacks() {
        OrderCreateTxEvent event = OrderCreateTxEvent.builder()
                .orderNo("ORD_CHECK_RB")
                .idempotencyKey("idem-rb")
                .userId(10001L)
                .eventId(1001L)
                .tierId(2001L)
                .bucketNo(2)
                .ticketCount(1)
                .traceId("trace_rb")
                .build();
        Message<OrderCreateTxEvent> msg = MessageBuilder.withPayload(event).build();

        when(valueOperations.get(HitBucketStore.hitBucketKey("ORD_CHECK_RB"))).thenReturn(null);
        when(ticketRedisLuaExecutor.hasReservation(eq(2001L), anyInt(), eq("ORD_CHECK_RB"))).thenReturn(false);
        when(orderMapper.selectByOrderNo("ORD_CHECK_RB")).thenReturn(null);

        RocketMQLocalTransactionState state = listener.checkLocalTransaction(msg);

        assertThat(state).isEqualTo(RocketMQLocalTransactionState.ROLLBACK);
        verify(ticketRedisLuaExecutor).releaseUserLimit(1001L, 10001L, "idem-rb");
    }
}
