package com.ticket.order;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ticket.common.api.client.InventoryFeignClient;
import com.ticket.common.api.client.UserHolderFeignClient;
import com.ticket.common.api.dto.EventTierSnapshotDTO;
import com.ticket.common.api.dto.GrabPrecheckRequest;
import com.ticket.common.api.dto.HolderInfoDTO;
import com.ticket.common.core.enums.EventStatus;
import com.ticket.common.core.exception.BizException;
import com.ticket.common.core.exception.ErrorCode;
import com.ticket.common.core.id.SnowflakeIdGenerator;
import com.ticket.common.core.result.Result;
import com.ticket.common.core.trace.TraceIdConstants;
import com.ticket.common.mq.constants.MqTopicConstants;
import com.ticket.common.redis.key.RedisKeyBuilder;
import com.ticket.common.redis.lua.BucketDeductResult;
import com.ticket.common.redis.lua.LimitReserveResult;
import com.ticket.common.redis.lua.TicketRedisLuaExecutor;
import com.ticket.order.config.OrderExecutorConfig;
import com.ticket.order.config.OrderProperties;
import com.ticket.order.dto.GrabOrderRequest;
import com.ticket.order.dto.GrabOrderResponse;
import com.ticket.order.mapper.OrderMapper;
import com.ticket.order.metrics.OrderMetrics;
import com.ticket.order.mq.OrderCreateTransactionListener;
import com.ticket.order.service.HitBucketStore;
import com.ticket.order.service.OrderGrabService;
import com.ticket.order.service.OrderLocalCacheService;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.apache.rocketmq.client.producer.LocalTransactionState;
import org.apache.rocketmq.client.producer.TransactionSendResult;
import org.apache.rocketmq.spring.core.RocketMQLocalTransactionState;
import org.apache.rocketmq.spring.core.RocketMQTemplate;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.slf4j.MDC;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.messaging.Message;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

import java.time.LocalDateTime;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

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
class OrderGrabServiceTest {

    @Mock
    private InventoryFeignClient inventoryFeignClient;
    @Mock
    private UserHolderFeignClient userHolderFeignClient;
    @Mock
    private TicketRedisLuaExecutor ticketRedisLuaExecutor;
    @Mock
    private StringRedisTemplate stringRedisTemplate;
    @Mock
    private ValueOperations<String, String> valueOperations;
    @Mock
    private RocketMQTemplate rocketMQTemplate;
    @Mock
    private OrderMapper orderMapper;

    private OrderProperties properties;
    private SimpleMeterRegistry meterRegistry;
    private OrderMetrics orderMetrics;
    private OrderLocalCacheService localCacheService;
    private HitBucketStore hitBucketStore;
    private OrderCreateTransactionListener txListener;
    private ThreadPoolTaskExecutor grabExecutor;
    private OrderGrabService orderGrabService;

    @BeforeEach
    void setUp() {
        properties = new OrderProperties();
        properties.setSoldOutCacheTtlMillis(1000L);
        properties.setTierCacheTtlSeconds(3L);
        properties.setBucketModeCacheTtlMillis(1000L);
        properties.setBucketProbeMax(3);

        meterRegistry = new SimpleMeterRegistry();
        orderMetrics = new OrderMetrics(meterRegistry);
        localCacheService = new OrderLocalCacheService(inventoryFeignClient, stringRedisTemplate, properties);
        hitBucketStore = new HitBucketStore(stringRedisTemplate, properties);
        txListener = new OrderCreateTransactionListener(
                ticketRedisLuaExecutor,
                hitBucketStore,
                localCacheService,
                inventoryFeignClient,
                orderMapper,
                properties,
                orderMetrics,
                new ObjectMapper()
        );
        grabExecutor = new OrderExecutorConfig().grabExecutor(properties);
        orderGrabService = new OrderGrabService(
                localCacheService,
                userHolderFeignClient,
                ticketRedisLuaExecutor,
                rocketMQTemplate,
                new SnowflakeIdGenerator(1, 1),
                grabExecutor,
                properties,
                orderMetrics
        );

        lenient().when(stringRedisTemplate.opsForValue()).thenReturn(valueOperations);
    }

    @AfterEach
    void tearDown() {
        grabExecutor.shutdown();
        MDC.clear();
    }

    private void stubCommonHappyPath(long userId, long eventId, long tierId, int bucketCount) {
        when(inventoryFeignClient.getTierSnapshot(tierId)).thenReturn(Result.ok(
                EventTierSnapshotDTO.builder()
                        .eventId(eventId)
                        .tierId(tierId)
                        .eventTitle("2026 巅峰巡回演唱会")
                        .tierName("看台380")
                        .priceFen(38000L)
                        .perUserLimit(2)
                        .bucketCount(bucketCount)
                        .eventStatus(EventStatus.ON_SALE.getCode())
                        .saleStartTime(LocalDateTime.now().minusHours(1))
                        .saleEndTime(LocalDateTime.now().plusHours(2))
                        .build()
        ));
        lenient().when(userHolderFeignClient.verifyGrabTokenAndHolders(any(GrabPrecheckRequest.class)))
                .thenReturn(Result.ok(List.of(
                        HolderInfoDTO.builder()
                                .holderId(50001L)
                                .userId(userId)
                                .realName("张三")
                                .idCardMask("310***********1234")
                                .idCardHash("hash_50001")
                                .build()
                )));
        lenient().when(ticketRedisLuaExecutor.reserveUserLimit(eq(eventId), eq(userId), anyString(), eq(1), eq(2), anyLong()))
                .thenReturn(LimitReserveResult.SUCCESS);
    }

    private void wireRealTransactionListener() {
        when(rocketMQTemplate.sendMessageInTransaction(eq(MqTopicConstants.TOPIC_ORDER_CREATE), any(Message.class), any()))
                .thenAnswer(invocation -> {
                    Message<?> msg = invocation.getArgument(1);
                    Object arg = invocation.getArgument(2);
                    RocketMQLocalTransactionState state = txListener.executeLocalTransaction(msg, arg);
                    TransactionSendResult result = new TransactionSendResult();
                    if (state == RocketMQLocalTransactionState.COMMIT) {
                        result.setLocalTransactionState(LocalTransactionState.COMMIT_MESSAGE);
                    } else if (state == RocketMQLocalTransactionState.ROLLBACK) {
                        result.setLocalTransactionState(LocalTransactionState.ROLLBACK_MESSAGE);
                    } else {
                        result.setLocalTransactionState(LocalTransactionState.UNKNOW);
                    }
                    return result;
                });
    }

    @Test
    void grabOrder_directHitSuccess_usesSingleMergedPrecheckCachesStockModeAndSkipsSaveHitBucket() {
        long userId = 16L; // floorMod(Long.hashCode(16), 16) == 0
        stubCommonHappyPath(userId, 1001L, 2001L, 16);
        when(valueOperations.get(RedisKeyBuilder.tierBucketModeKey(2001L))).thenReturn("MULTI");
        when(ticketRedisLuaExecutor.deductBucketStock(eq(2001L), eq(0), anyString(), eq(1), eq(userId), anyLong()))
                .thenReturn(BucketDeductResult.SUCCESS);
        wireRealTransactionListener();

        GrabOrderRequest request = GrabOrderRequest.builder()
                .eventId(1001L)
                .tierId(2001L)
                .ticketCount(1)
                .holderIds(List.of(50001L))
                .build();

        GrabOrderResponse resp1 = orderGrabService.grabOrder(userId, "idem-001", "gt_valid", request);
        GrabOrderResponse resp2 = orderGrabService.grabOrder(userId, "idem-002", "gt_valid_2", request);

        assertThat(resp1.getOrderNo()).startsWith("ORD");
        assertThat(resp1.getHitBucket()).isEqualTo(0);
        assertThat(resp1.getStatus()).isEqualTo("QUEUING");
        assertThat(resp2.getHitBucket()).isEqualTo(0);
        assertThat(meterRegistry.counter(OrderMetrics.METRIC_GRAB_REQUESTS, "result", "accepted").count()).isEqualTo(2.0);

        // AC-PERF.1: Single merged RPC used; legacy 2-hop Feign endpoints never invoked
        verify(userHolderFeignClient, times(2)).verifyGrabTokenAndHolders(any(GrabPrecheckRequest.class));
        verify(userHolderFeignClient, never()).verifyAndConsumeGrabToken(anyLong(), anyLong(), anyString());
        verify(userHolderFeignClient, never()).validateAndGetHolders(any());

        // 1s local Caffeine cache for stock:mode:{tierId}: Redis GET executed only ONCE across 2 grabs
        verify(valueOperations, times(1)).get(RedisKeyBuilder.tierBucketModeKey(2001L));

        // Direct hit on startBucket skips redundant synchronous Redis SET order:hit_bucket:{orderNo}
        verify(valueOperations, never()).set(eq(HitBucketStore.hitBucketKey(resp1.getOrderNo())), anyString(), any());
        verify(valueOperations, never()).set(eq(HitBucketStore.hitBucketKey(resp2.getOrderNo())), anyString(), any());
    }

    @Test
    void grabOrder_bucket0Insufficient_borrowsBucket1AndPersistsTrueHitBucket() {
        long userId = 16L; // startBucket == 0
        stubCommonHappyPath(userId, 1001L, 2001L, 16);
        when(valueOperations.get(RedisKeyBuilder.tierBucketModeKey(2001L))).thenReturn("MULTI");
        when(ticketRedisLuaExecutor.deductBucketStock(eq(2001L), eq(0), anyString(), eq(1), eq(userId), anyLong()))
                .thenReturn(BucketDeductResult.INSUFFICIENT_STOCK);
        when(ticketRedisLuaExecutor.deductBucketStock(eq(2001L), eq(1), anyString(), eq(1), eq(userId), anyLong()))
                .thenReturn(BucketDeductResult.SUCCESS);
        wireRealTransactionListener();

        GrabOrderRequest request = GrabOrderRequest.builder()
                .eventId(1001L)
                .tierId(2001L)
                .ticketCount(1)
                .holderIds(List.of(50001L))
                .build();

        GrabOrderResponse response = orderGrabService.grabOrder(userId, "idem-borrow-1", "gt_valid", request);

        assertThat(response.getHitBucket()).isEqualTo(1);
        assertThat(response.getStatus()).isEqualTo("QUEUING");
        assertThat(meterRegistry.counter(OrderMetrics.METRIC_BUCKET_BORROW, "tier_id", "2001").count()).isEqualTo(1.0);
        verify(valueOperations).set(eq(HitBucketStore.hitBucketKey(response.getOrderNo())), eq("1"), any());
    }

    @Test
    void grabOrder_allProbedBucketsSoldOut_releasesUserLimitMarks1sSoldOutBarrierAndThrows20005() {
        long userId = 16L; // startBucket == 0 -> probes 0, 1, 2
        stubCommonHappyPath(userId, 1001L, 2001L, 16);
        when(valueOperations.get(RedisKeyBuilder.tierBucketModeKey(2001L))).thenReturn("MULTI");
        when(ticketRedisLuaExecutor.deductBucketStock(eq(2001L), anyInt(), anyString(), eq(1), eq(userId), anyLong()))
                .thenReturn(BucketDeductResult.INSUFFICIENT_STOCK);
        when(inventoryFeignClient.getTierTotalRemainingStock(2001L)).thenReturn(Result.ok(0));
        wireRealTransactionListener();

        GrabOrderRequest request = GrabOrderRequest.builder()
                .eventId(1001L)
                .tierId(2001L)
                .ticketCount(1)
                .holderIds(List.of(50001L))
                .build();

        assertThatThrownBy(() -> orderGrabService.grabOrder(userId, "idem-soldout-1", "gt_valid", request))
                .isInstanceOf(BizException.class)
                .extracting(ex -> ((BizException) ex).getErrorCode())
                .isEqualTo(ErrorCode.STOCK_SOLD_OUT);

        verify(ticketRedisLuaExecutor, times(3))
                .deductBucketStock(eq(2001L), anyInt(), anyString(), eq(1), eq(userId), anyLong());
        verify(ticketRedisLuaExecutor).releaseUserLimit(1001L, userId, "idem-soldout-1");
        assertThat(localCacheService.isSoldOut(2001L)).isTrue();

        // Second request within 1s MUST be short-circuited without touching Feign or Redis Lua
        assertThatThrownBy(() -> orderGrabService.grabOrder(userId, "idem-soldout-2", "gt_valid", request))
                .isInstanceOf(BizException.class)
                .extracting(ex -> ((BizException) ex).getErrorCode())
                .isEqualTo(ErrorCode.STOCK_SOLD_OUT);

        verify(userHolderFeignClient, times(1)).verifyGrabTokenAndHolders(any(GrabPrecheckRequest.class));
        assertThat(meterRegistry.counter(OrderMetrics.METRIC_GRAB_REQUESTS, "result", "sold_out").count()).isEqualTo(2.0);
    }

    @Test
    void grabOrder_mergedMode_probesOnlyBucketZero() {
        long userId = 10007L; // non-zero hash, but MERGED mode forces bucket 0 only
        stubCommonHappyPath(userId, 1001L, 2001L, 16);
        when(valueOperations.get(RedisKeyBuilder.tierBucketModeKey(2001L))).thenReturn("MERGED");
        when(ticketRedisLuaExecutor.deductBucketStock(eq(2001L), eq(0), anyString(), eq(1), eq(userId), anyLong()))
                .thenReturn(BucketDeductResult.SUCCESS);
        wireRealTransactionListener();

        GrabOrderRequest request = GrabOrderRequest.builder()
                .eventId(1001L)
                .tierId(2001L)
                .ticketCount(1)
                .holderIds(List.of(50001L))
                .build();

        GrabOrderResponse response = orderGrabService.grabOrder(userId, "idem-merged-1", "gt_valid", request);

        assertThat(response.getHitBucket()).isEqualTo(0);
        verify(ticketRedisLuaExecutor, times(1))
                .deductBucketStock(eq(2001L), eq(0), anyString(), eq(1), eq(userId), anyLong());
    }

    @Test
    void grabOrder_downstreamHolderInvalidBizException_propagates10005AndRecordsRejected() {
        long userId = 10001L;
        stubCommonHappyPath(userId, 1001L, 2001L, 16);
        when(userHolderFeignClient.verifyGrabTokenAndHolders(any(GrabPrecheckRequest.class)))
                .thenThrow(new BizException(ErrorCode.HOLDER_INVALID, "观演人不属于当前用户"));

        GrabOrderRequest request = GrabOrderRequest.builder()
                .eventId(1001L).tierId(2001L).ticketCount(1).holderIds(List.of(99999L)).build();

        assertThatThrownBy(() -> orderGrabService.grabOrder(userId, "idem-hinv", "gt_valid", request))
                .isInstanceOf(BizException.class)
                .extracting(ex -> ((BizException) ex).getErrorCode())
                .isEqualTo(ErrorCode.HOLDER_INVALID);

        assertThat(meterRegistry.counter(OrderMetrics.METRIC_GRAB_REQUESTS, "result", "rejected").count()).isEqualTo(1.0);
        verify(ticketRedisLuaExecutor, never()).reserveUserLimit(anyLong(), anyLong(), anyString(), anyInt(), anyInt(), anyLong());
    }

    @Test
    void grabOrder_holderCountMismatch_throws30005() {
        GrabOrderRequest request = GrabOrderRequest.builder()
                .eventId(1001L)
                .tierId(2001L)
                .ticketCount(2)
                .holderIds(List.of(50001L, 50001L))
                .build();

        assertThatThrownBy(() -> orderGrabService.grabOrder(10001L, "idem-mismatch", "gt_valid", request))
                .isInstanceOf(BizException.class)
                .extracting(ex -> ((BizException) ex).getErrorCode())
                .isEqualTo(ErrorCode.HOLDER_COUNT_MISMATCH);
    }

    @Test
    void grabOrder_duplicateIdempotencyKey_throws30001() {
        long userId = 10001L;
        stubCommonHappyPath(userId, 1001L, 2001L, 16);
        when(ticketRedisLuaExecutor.reserveUserLimit(eq(1001L), eq(userId), eq("idem-dup"), eq(1), eq(2), anyLong()))
                .thenReturn(LimitReserveResult.DUPLICATE_REQUEST);

        GrabOrderRequest request = GrabOrderRequest.builder()
                .eventId(1001L).tierId(2001L).ticketCount(1).holderIds(List.of(50001L)).build();

        assertThatThrownBy(() -> orderGrabService.grabOrder(userId, "idem-dup", "gt_valid", request))
                .isInstanceOf(BizException.class)
                .extracting(ex -> ((BizException) ex).getErrorCode())
                .isEqualTo(ErrorCode.DUPLICATE_GRAB_REQUEST);
        assertThat(meterRegistry.counter(OrderMetrics.METRIC_GRAB_REQUESTS, "result", "duplicate").count()).isEqualTo(1.0);
        verify(rocketMQTemplate, never()).sendMessageInTransaction(anyString(), any(Message.class), any());
    }

    @Test
    void grabOrder_limitExceeded_throws30002() {
        long userId = 10001L;
        stubCommonHappyPath(userId, 1001L, 2001L, 16);
        when(ticketRedisLuaExecutor.reserveUserLimit(eq(1001L), eq(userId), eq("idem-lim"), eq(1), eq(2), anyLong()))
                .thenReturn(LimitReserveResult.LIMIT_EXCEEDED);

        GrabOrderRequest request = GrabOrderRequest.builder()
                .eventId(1001L).tierId(2001L).ticketCount(1).holderIds(List.of(50001L)).build();

        assertThatThrownBy(() -> orderGrabService.grabOrder(userId, "idem-lim", "gt_valid", request))
                .isInstanceOf(BizException.class)
                .extracting(ex -> ((BizException) ex).getErrorCode())
                .isEqualTo(ErrorCode.LIMIT_EXCEEDED);
        assertThat(meterRegistry.counter(OrderMetrics.METRIC_GRAB_REQUESTS, "result", "limit_exceeded").count()).isEqualTo(1.0);
    }

    @Test
    void grabExecutor_bug05_saturatedRejectionRecordsRejectedMetricAndThrows42900_andPropagatesMdc() throws Exception {
        OrderProperties smallProps = new OrderProperties();
        smallProps.setGrabPoolCoreSize(1);
        smallProps.setGrabPoolMaxSize(1);
        smallProps.setGrabPoolQueueCapacity(0);
        ThreadPoolTaskExecutor smallPool = new OrderExecutorConfig().grabExecutor(smallProps);
        OrderGrabService saturatedService = new OrderGrabService(
                localCacheService,
                userHolderFeignClient,
                ticketRedisLuaExecutor,
                rocketMQTemplate,
                new SnowflakeIdGenerator(1, 2),
                smallPool,
                smallProps,
                orderMetrics
        );

        try {
            MDC.put(TraceIdConstants.MDC_TRACE_ID, "trace1234567890abcdef");
            CountDownLatch started = new CountDownLatch(1);
            CountDownLatch release = new CountDownLatch(1);
            AtomicReference<String> capturedTrace = new AtomicReference<>();

            smallPool.execute(() -> {
                capturedTrace.set(MDC.get(TraceIdConstants.MDC_TRACE_ID));
                started.countDown();
                try {
                    release.await(5, TimeUnit.SECONDS);
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                }
            });

            assertThat(started.await(2, TimeUnit.SECONDS)).isTrue();
            assertThat(capturedTrace.get()).isEqualTo("trace1234567890abcdef");

            // Raw pool throws RejectedExecutionException (never CallerRunsPolicy)
            assertThatThrownBy(() -> smallPool.execute(() -> { }))
                    .isInstanceOf(RejectedExecutionException.class);

            // BUG-05: OrderGrabService catches RejectedExecutionException, increments result="rejected", and throws 42900
            GrabOrderRequest request = GrabOrderRequest.builder()
                    .eventId(1001L).tierId(2001L).ticketCount(1).holderIds(List.of(50001L)).build();

            assertThatThrownBy(() -> saturatedService.grabOrderAsync(10001L, "idem-sat", "gt_sat", request))
                    .isInstanceOf(BizException.class)
                    .extracting(ex -> ((BizException) ex).getErrorCode())
                    .isEqualTo(ErrorCode.TOO_MANY_REQUESTS);

            assertThat(meterRegistry.counter(OrderMetrics.METRIC_GRAB_REQUESTS, "result", "rejected").count())
                    .isEqualTo(1.0);

            release.countDown();
        } finally {
            smallPool.shutdown();
        }
    }
}
