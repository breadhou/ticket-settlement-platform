package com.ticket.order.service;

import com.ticket.common.api.client.UserHolderFeignClient;
import com.ticket.common.api.dto.EventTierSnapshotDTO;
import com.ticket.common.api.dto.GrabPrecheckRequest;
import com.ticket.common.api.dto.HolderInfoDTO;
import com.ticket.common.core.enums.EventStatus;
import com.ticket.common.core.exception.BizException;
import com.ticket.common.core.exception.ErrorCode;
import com.ticket.common.core.id.SnowflakeIdGenerator;
import com.ticket.common.core.money.MoneyUtils;
import com.ticket.common.core.result.Result;
import com.ticket.common.mq.constants.MqTopicConstants;
import com.ticket.common.mq.event.OrderCreateTxEvent;
import com.ticket.common.mq.trace.TraceIdMqHelper;
import com.ticket.common.redis.lua.LimitReserveResult;
import com.ticket.common.redis.lua.TicketRedisLuaExecutor;
import com.ticket.order.config.OrderExecutorConfig;
import com.ticket.order.config.OrderProperties;
import com.ticket.order.dto.GrabOrderRequest;
import com.ticket.order.dto.GrabOrderResponse;
import com.ticket.order.dto.GrabTxContext;
import com.ticket.order.metrics.OrderMetrics;
import lombok.extern.slf4j.Slf4j;
import org.apache.rocketmq.client.producer.LocalTransactionState;
import org.apache.rocketmq.client.producer.TransactionSendResult;
import org.apache.rocketmq.spring.core.RocketMQTemplate;
import org.apache.rocketmq.spring.support.RocketMQHeaders;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.messaging.Message;
import org.springframework.messaging.support.MessageBuilder;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.RejectedExecutionException;

/**
 * High-concurrency ticket grab orchestrator (V2: single merged precheck RPC, 1s stock:mode cache,
 * Servlet 3.1 non-blocking async dispatch via grabExecutor, BUG-04 & BUG-05 closed).
 */
@Slf4j
@Service
public class OrderGrabService {

    public static final String STATUS_QUEUING = "QUEUING";

    private final OrderLocalCacheService localCacheService;
    private final UserHolderFeignClient userHolderFeignClient;
    private final TicketRedisLuaExecutor ticketRedisLuaExecutor;
    private final RocketMQTemplate rocketMQTemplate;
    private final SnowflakeIdGenerator snowflakeIdGenerator;
    private final ThreadPoolTaskExecutor grabExecutor;
    private final OrderProperties orderProperties;
    private final OrderMetrics orderMetrics;

    public OrderGrabService(OrderLocalCacheService localCacheService,
                            UserHolderFeignClient userHolderFeignClient,
                            TicketRedisLuaExecutor ticketRedisLuaExecutor,
                            RocketMQTemplate rocketMQTemplate,
                            SnowflakeIdGenerator snowflakeIdGenerator,
                            @Qualifier(OrderExecutorConfig.GRAB_EXECUTOR_BEAN) ThreadPoolTaskExecutor grabExecutor,
                            OrderProperties orderProperties,
                            OrderMetrics orderMetrics) {
        this.localCacheService = localCacheService;
        this.userHolderFeignClient = userHolderFeignClient;
        this.ticketRedisLuaExecutor = ticketRedisLuaExecutor;
        this.rocketMQTemplate = rocketMQTemplate;
        this.snowflakeIdGenerator = snowflakeIdGenerator;
        this.grabExecutor = grabExecutor;
        this.orderProperties = orderProperties;
        this.orderMetrics = orderMetrics;
    }

    /**
     * Non-blocking async entry point for Servlet 3.1 dispatch: validates inputs fast, submits the grab
     * pipeline onto grabExecutor (releasing the Tomcat thread immediately), and accurately records
     * ticket_grab_requests_total{result="rejected"} on RejectedExecutionException (BUG-05).
     */
    public CompletableFuture<GrabOrderResponse> grabOrderAsync(Long userId,
                                                               String idempotencyKey,
                                                               String grabToken,
                                                               GrabOrderRequest request) {
        validateBasicInputs(userId, idempotencyKey, grabToken, request);
        try {
            return CompletableFuture.supplyAsync(
                    () -> executeGrabPipeline(userId, idempotencyKey, grabToken, request),
                    grabExecutor
            );
        } catch (RejectedExecutionException ex) {
            orderMetrics.recordGrab("rejected");
            throw new BizException(ErrorCode.TOO_MANY_REQUESTS);
        }
    }

    /**
     * Synchronous convenience wrapper delegating to grabOrderAsync for callers/tests expecting a direct result.
     */
    public GrabOrderResponse grabOrder(Long userId,
                                       String idempotencyKey,
                                       String grabToken,
                                       GrabOrderRequest request) {
        try {
            return grabOrderAsync(userId, idempotencyKey, grabToken, request).join();
        } catch (CompletionException ex) {
            Throwable cause = ex.getCause();
            if (cause instanceof BizException bizEx) {
                throw bizEx;
            }
            if (cause instanceof RuntimeException runtimeEx) {
                throw runtimeEx;
            }
            throw new BizException(ErrorCode.INTERNAL_ERROR, "抢票执行异常", cause);
        }
    }

    private void validateBasicInputs(Long userId,
                                     String idempotencyKey,
                                     String grabToken,
                                     GrabOrderRequest request) {
        if (userId == null || userId <= 0) {
            throw new BizException(ErrorCode.UNAUTHORIZED, "缺少有效用户身份(X-User-Id)");
        }
        if (idempotencyKey == null || idempotencyKey.isBlank()) {
            throw new BizException(ErrorCode.BAD_REQUEST, "缺少必填请求头 X-Idempotency-Key");
        }
        if (grabToken == null || grabToken.isBlank()) {
            throw new BizException(ErrorCode.GRAB_TOKEN_INVALID, "缺少必填请求头 X-Grab-Token");
        }
        if (request == null || request.getEventId() == null || request.getTierId() == null) {
            throw new BizException(ErrorCode.BAD_REQUEST, "场次ID与票档ID不能为空");
        }
        if (request.getTicketCount() == null || request.getTicketCount() <= 0) {
            throw new BizException(ErrorCode.BAD_REQUEST, "购票张数必须大于0");
        }
        if (request.getHolderIds() == null || request.getHolderIds().isEmpty()) {
            throw new BizException(ErrorCode.HOLDER_COUNT_MISMATCH);
        }
        Set<Long> dedupHolders = new LinkedHashSet<>();
        for (Long holderId : request.getHolderIds()) {
            if (holderId != null) {
                dedupHolders.add(holderId);
            }
        }
        if (dedupHolders.size() != request.getTicketCount()) {
            throw new BizException(ErrorCode.HOLDER_COUNT_MISMATCH);
        }
    }

    private GrabOrderResponse executeGrabPipeline(Long userId,
                                                  String idempotencyKey,
                                                  String grabToken,
                                                  GrabOrderRequest request) {
        Long eventId = request.getEventId();
        Long tierId = request.getTierId();
        int ticketCount = request.getTicketCount();
        List<Long> dedupHolderIds = new ArrayList<>(new LinkedHashSet<>(request.getHolderIds()));

        // 1. 1s local Caffeine sold-out barrier protecting downstream services, Redis, and RocketMQ
        if (localCacheService.isSoldOut(tierId)) {
            orderMetrics.recordGrab("sold_out");
            throw new BizException(ErrorCode.STOCK_SOLD_OUT);
        }

        // 2. Fetch tier snapshot (3s local cache) and validate ON_SALE & sale window before consuming grabToken
        EventTierSnapshotDTO tierSnapshot = localCacheService.getTierSnapshot(tierId);
        validateTierOnSale(eventId, tierSnapshot);

        // 3. Single merged pooled RPC (AC-PERF.1): validates cached real-name holders first, then atomically consumes grabToken
        Result<List<HolderInfoDTO>> precheckResult;
        try {
            precheckResult = userHolderFeignClient.verifyGrabTokenAndHolders(
                    GrabPrecheckRequest.builder()
                            .eventId(eventId)
                            .userId(userId)
                            .grabToken(grabToken)
                            .holderIds(dedupHolderIds)
                            .build()
            );
        } catch (BizException ex) {
            if (ex.getErrorCode() == ErrorCode.HOLDER_INVALID || ex.getErrorCode() == ErrorCode.GRAB_TOKEN_INVALID) {
                orderMetrics.recordGrab("rejected");
            }
            throw ex;
        }
        if (precheckResult == null) {
            orderMetrics.recordGrab("error");
            throw new BizException(ErrorCode.SERVICE_UNAVAILABLE, "用户预检服务响应为空");
        }
        if (!precheckResult.isSuccess()) {
            orderMetrics.recordGrab("rejected");
            ErrorCode matched = ErrorCode.findByCode(precheckResult.getCode())
                    .orElse(ErrorCode.HOLDER_INVALID);
            throw new BizException(matched,
                    precheckResult.getMessage() != null ? precheckResult.getMessage() : matched.getMessage());
        }
        List<HolderInfoDTO> holders = precheckResult.getData();
        if (holders == null || holders.size() != dedupHolderIds.size()) {
            orderMetrics.recordGrab("rejected");
            throw new BizException(ErrorCode.HOLDER_INVALID);
        }

        // 4. Atomic idempotency + per-user limit reservation via limit_reserve.lua
        int perUserLimit = tierSnapshot.getPerUserLimit() != null ? tierSnapshot.getPerUserLimit() : 2;
        LimitReserveResult limitResult = ticketRedisLuaExecutor.reserveUserLimit(
                eventId, userId, idempotencyKey, ticketCount, perUserLimit, orderProperties.getReservationTtlSeconds()
        );
        if (limitResult == LimitReserveResult.DUPLICATE_REQUEST) {
            orderMetrics.recordGrab("duplicate");
            throw new BizException(ErrorCode.DUPLICATE_GRAB_REQUEST);
        }
        if (limitResult == LimitReserveResult.LIMIT_EXCEEDED) {
            orderMetrics.recordGrab("limit_exceeded");
            throw new BizException(ErrorCode.LIMIT_EXCEEDED);
        }

        // 5. Generate Snowflake orderNo and determine bucket routing via 1s local stock:mode cache
        String orderNo = snowflakeIdGenerator.nextIdWithPrefix("ORD");
        int bucketCount = (tierSnapshot.getBucketCount() != null && tierSnapshot.getBucketCount() > 0)
                ? tierSnapshot.getBucketCount()
                : 16;
        boolean mergedMode = localCacheService.isMergedBucketMode(tierId);
        int startBucket = mergedMode ? 0 : Math.floorMod(Long.hashCode(userId), bucketCount);

        long unitPriceFen = tierSnapshot.getPriceFen();
        long totalAmountFen = MoneyUtils.multiply(unitPriceFen, ticketCount);
        String traceId = TraceIdMqHelper.currentTraceIdOrGenerate();

        List<OrderCreateTxEvent.OrderHolderSnapshot> holderSnapshots = holders.stream()
                .map(h -> OrderCreateTxEvent.OrderHolderSnapshot.builder()
                        .holderId(h.getHolderId())
                        .realName(h.getRealName())
                        .idCardHash(h.getIdCardHash())
                        .build())
                .toList();

        OrderCreateTxEvent txEvent = OrderCreateTxEvent.builder()
                .orderNo(orderNo)
                .idempotencyKey(idempotencyKey)
                .userId(userId)
                .eventId(eventId)
                .tierId(tierId)
                .bucketNo(startBucket)
                .ticketCount(ticketCount)
                .unitPriceFen(unitPriceFen)
                .totalAmountFen(totalAmountFen)
                .holders(holderSnapshots)
                .traceId(traceId)
                .createdAtEpochMs(System.currentTimeMillis())
                .build();

        GrabTxContext txContext = GrabTxContext.builder()
                .eventId(eventId)
                .tierId(tierId)
                .userId(userId)
                .orderNo(orderNo)
                .idempotencyKey(idempotencyKey)
                .ticketCount(ticketCount)
                .startBucket(startBucket)
                .bucketCount(bucketCount)
                .mergedMode(mergedMode)
                .traceId(traceId)
                .build();

        MessageBuilder<OrderCreateTxEvent> msgBuilder = MessageBuilder.withPayload(txEvent)
                .setHeader(RocketMQHeaders.KEYS, orderNo);
        Map<String, Object> traceHeaders = TraceIdMqHelper.buildTraceHeaders(traceId);
        traceHeaders.forEach(msgBuilder::setHeader);
        Message<OrderCreateTxEvent> message = msgBuilder.build();

        // 6. Send RocketMQ Transaction Half-Message -> executes bucket_deduct.lua in executeLocalTransaction
        TransactionSendResult sendResult;
        try {
            sendResult = rocketMQTemplate.sendMessageInTransaction(
                    MqTopicConstants.TOPIC_ORDER_CREATE,
                    message,
                    txContext
            );
        } catch (Exception ex) {
            if (txContext.getDeductResult() == null) {
                safeReleaseUserLimit(eventId, userId, idempotencyKey);
            }
            orderMetrics.recordGrab("error");
            log.error("Failed to send TOPIC_ORDER_CREATE transaction message for orderNo={}", orderNo, ex);
            throw new BizException(ErrorCode.SERVICE_UNAVAILABLE, "抢票排队通道繁忙，请稍后重试", ex);
        }

        if (sendResult != null && sendResult.getLocalTransactionState() == LocalTransactionState.COMMIT_MESSAGE) {
            int hitBucket = txContext.getHitBucket() != null ? txContext.getHitBucket() : startBucket;
            orderMetrics.recordGrab("accepted");
            return GrabOrderResponse.builder()
                    .orderNo(orderNo)
                    .hitBucket(hitBucket)
                    .status(STATUS_QUEUING)
                    .build();
        }

        ErrorCode failureCode = txContext.getFailureErrorCode();
        if (failureCode == ErrorCode.STOCK_NOT_WARMED_UP) {
            orderMetrics.recordGrab("not_warmed_up");
            throw new BizException(ErrorCode.STOCK_NOT_WARMED_UP);
        }
        if (failureCode == ErrorCode.STOCK_SOLD_OUT) {
            orderMetrics.recordGrab("sold_out");
            throw new BizException(ErrorCode.STOCK_SOLD_OUT);
        }

        orderMetrics.recordGrab("sold_out");
        throw new BizException(ErrorCode.STOCK_SOLD_OUT);
    }

    private void validateTierOnSale(Long eventId, EventTierSnapshotDTO snapshot) {
        if (!Objects.equals(eventId, snapshot.getEventId())) {
            throw new BizException(ErrorCode.TIER_NOT_FOUND, "票档不属于指定演出场次");
        }
        if (snapshot.getEventStatus() == null || snapshot.getEventStatus() != EventStatus.ON_SALE.getCode()) {
            throw new BizException(ErrorCode.EVENT_NOT_ON_SALE);
        }
        LocalDateTime now = LocalDateTime.now();
        if (snapshot.getSaleStartTime() != null && now.isBefore(snapshot.getSaleStartTime())) {
            throw new BizException(ErrorCode.EVENT_NOT_ON_SALE, "演出尚未开票");
        }
        if (snapshot.getSaleEndTime() != null && now.isAfter(snapshot.getSaleEndTime())) {
            throw new BizException(ErrorCode.EVENT_NOT_ON_SALE, "演出已结束售票");
        }
    }

    private void safeReleaseUserLimit(long eventId, long userId, String idempotencyKey) {
        try {
            ticketRedisLuaExecutor.releaseUserLimit(eventId, userId, idempotencyKey);
        } catch (Exception ex) {
            log.error("Failed to release user limit for eventId={}, userId={}, key={}",
                    eventId, userId, idempotencyKey, ex);
        }
    }
}
