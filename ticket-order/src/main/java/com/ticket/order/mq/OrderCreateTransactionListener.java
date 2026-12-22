package com.ticket.order.mq;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ticket.common.api.client.InventoryFeignClient;
import com.ticket.common.core.exception.ErrorCode;
import com.ticket.common.core.result.Result;
import com.ticket.common.mq.event.OrderCreateTxEvent;
import com.ticket.common.mq.trace.TraceIdMqHelper;
import com.ticket.common.redis.lua.BucketDeductResult;
import com.ticket.common.redis.lua.TicketRedisLuaExecutor;
import com.ticket.order.config.OrderProperties;
import com.ticket.order.dto.GrabTxContext;
import com.ticket.order.mapper.OrderMapper;
import com.ticket.order.metrics.OrderMetrics;
import com.ticket.order.service.HitBucketStore;
import com.ticket.order.service.OrderLocalCacheService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.rocketmq.spring.annotation.RocketMQTransactionListener;
import org.apache.rocketmq.spring.core.RocketMQLocalTransactionListener;
import org.apache.rocketmq.spring.core.RocketMQLocalTransactionState;
import org.springframework.messaging.Message;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * RocketMQ Transaction Listener for TOPIC_ORDER_CREATE (AC-4.2):
 * - executeLocalTransaction: performs ring-probing cross-bucket stock deduction via bucket_deduct.lua (up to K=3 buckets),
 *   persists true hitBucket to local context and Redis order:hit_bucket:{orderNo}, or releases user limit on rollback.
 * - checkLocalTransaction: verifies Redis reservation voucher via hasReservation(...) (with DB fallback) to adjudicate COMMIT/ROLLBACK.
 */
@Slf4j
@Component
@RocketMQTransactionListener
@RequiredArgsConstructor
public class OrderCreateTransactionListener implements RocketMQLocalTransactionListener {

    private static final int DEFAULT_BUCKET_COUNT = 16;

    private final TicketRedisLuaExecutor ticketRedisLuaExecutor;
    private final HitBucketStore hitBucketStore;
    private final OrderLocalCacheService localCacheService;
    private final InventoryFeignClient inventoryFeignClient;
    private final OrderMapper orderMapper;
    private final OrderProperties orderProperties;
    private final OrderMetrics orderMetrics;
    private final ObjectMapper objectMapper;

    @Override
    public RocketMQLocalTransactionState executeLocalTransaction(Message msg, Object arg) {
        GrabTxContext ctx = (arg instanceof GrabTxContext c) ? c : buildFallbackContext(msg);
        if (ctx == null) {
            log.error("Missing GrabTxContext in executeLocalTransaction");
            return RocketMQLocalTransactionState.ROLLBACK;
        }

        String traceId = TraceIdMqHelper.extractTraceId(msg != null ? msg.getHeaders() : null, ctx.getTraceId());
        return TraceIdMqHelper.supplyWithTraceId(traceId, () -> doExecuteLocalTransaction(ctx));
    }

    private RocketMQLocalTransactionState doExecuteLocalTransaction(GrabTxContext ctx) {
        long eventId = ctx.getEventId();
        long tierId = ctx.getTierId();
        long userId = ctx.getUserId();
        String orderNo = ctx.getOrderNo();
        String idempotencyKey = ctx.getIdempotencyKey();
        int ticketCount = ctx.getTicketCount();
        long ttlSeconds = orderProperties.getReservationTtlSeconds();

        int bucketCount = Math.max(1, ctx.getBucketCount() != null ? ctx.getBucketCount() : DEFAULT_BUCKET_COUNT);
        int startBucket = ctx.isMergedMode() ? 0 : Math.floorMod(ctx.getStartBucket() != null ? ctx.getStartBucket() : 0, bucketCount);
        int maxProbes = ctx.isMergedMode() ? 1 : Math.min(Math.max(1, orderProperties.getBucketProbeMax()), bucketCount);

        try {
            for (int i = 0; i < maxProbes; i++) {
                int candidateBucket = ctx.isMergedMode() ? 0 : (startBucket + i) % bucketCount;
                BucketDeductResult result = ticketRedisLuaExecutor.deductBucketStock(
                        tierId, candidateBucket, orderNo, ticketCount, userId, ttlSeconds
                );

                if (result == BucketDeductResult.SUCCESS) {
                    ctx.setHitBucket(candidateBucket);
                    ctx.setDeductResult(BucketDeductResult.SUCCESS);
                    if (candidateBucket != startBucket) {
                        orderMetrics.incrementBucketBorrow(tierId);
                        hitBucketStore.saveHitBucket(orderNo, candidateBucket);
                        log.info("Cross-bucket borrow succeeded: orderNo={}, tierId={}, startBucket={}, hitBucket={}",
                                orderNo, tierId, startBucket, candidateBucket);
                    }
                    return RocketMQLocalTransactionState.COMMIT;
                }

                if (result == BucketDeductResult.NOT_WARMED_UP) {
                    log.warn("Bucket stock not warmed up: orderNo={}, tierId={}, bucket={}", orderNo, tierId, candidateBucket);
                    ctx.setDeductResult(BucketDeductResult.NOT_WARMED_UP);
                    ctx.setFailureErrorCode(ErrorCode.STOCK_NOT_WARMED_UP);
                    safeReleaseUserLimit(eventId, userId, idempotencyKey);
                    return RocketMQLocalTransactionState.ROLLBACK;
                }
            }

            // All K probed buckets returned INSUFFICIENT_STOCK -> rollback user limit & conditionally trip 1s sold-out barrier
            log.info("All {} probed buckets sold out for orderNo={}, tierId={}, startBucket={}",
                    maxProbes, orderNo, tierId, startBucket);
            ctx.setDeductResult(BucketDeductResult.INSUFFICIENT_STOCK);
            ctx.setFailureErrorCode(ErrorCode.STOCK_SOLD_OUT);
            safeReleaseUserLimit(eventId, userId, idempotencyKey);
            checkAndMarkTierSoldOut(tierId, ctx.isMergedMode(), ticketCount);
            return RocketMQLocalTransactionState.ROLLBACK;
        } catch (Exception ex) {
            log.error("Unexpected error in executeLocalTransaction for orderNo={}", orderNo, ex);
            return RocketMQLocalTransactionState.UNKNOWN;
        }
    }

    @Override
    public RocketMQLocalTransactionState checkLocalTransaction(Message msg) {
        OrderCreateTxEvent event = deserializeEvent(msg);
        if (event == null || event.getOrderNo() == null) {
            log.error("Unable to deserialize OrderCreateTxEvent in checkLocalTransaction");
            return RocketMQLocalTransactionState.ROLLBACK;
        }

        String traceId = TraceIdMqHelper.extractTraceId(msg != null ? msg.getHeaders() : null, event.getTraceId());
        return TraceIdMqHelper.supplyWithTraceId(traceId, () -> doCheckLocalTransaction(event));
    }

    private RocketMQLocalTransactionState doCheckLocalTransaction(OrderCreateTxEvent event) {
        String orderNo = event.getOrderNo();
        long tierId = event.getTierId();

        // 1. Check persisted hitBucket first
        Integer persistedHitBucket = hitBucketStore.getHitBucket(orderNo);
        if (persistedHitBucket != null
                && ticketRedisLuaExecutor.hasReservation(tierId, persistedHitBucket, orderNo)) {
            log.info("checkLocalTransaction COMMIT via order:hit_bucket: orderNo={}, hitBucket={}",
                    orderNo, persistedHitBucket);
            return RocketMQLocalTransactionState.COMMIT;
        }

        // 2. Probe candidate buckets (startBucket + ring neighbors + bucket 0 for MERGED mode)
        int startBucket = event.getBucketNo() != null ? event.getBucketNo() : 0;
        int probeMax = Math.max(1, orderProperties.getBucketProbeMax());
        Set<Integer> candidateBuckets = new LinkedHashSet<>();
        for (int i = 0; i < probeMax; i++) {
            candidateBuckets.add((startBucket + i) % DEFAULT_BUCKET_COUNT);
        }
        candidateBuckets.add(0);

        for (int bucket : candidateBuckets) {
            if (ticketRedisLuaExecutor.hasReservation(tierId, bucket, orderNo)) {
                if (bucket != startBucket) {
                    hitBucketStore.saveHitBucket(orderNo, bucket);
                }
                log.info("checkLocalTransaction COMMIT via Redis reservation probe: orderNo={}, hitBucket={}",
                        orderNo, bucket);
                return RocketMQLocalTransactionState.COMMIT;
            }
        }

        // 3. Fallback DB check in case reservation TTL expired after order was already persisted
        if (orderMapper.selectByOrderNo(orderNo) != null) {
            log.info("checkLocalTransaction COMMIT via DB t_order fallback: orderNo={}", orderNo);
            return RocketMQLocalTransactionState.COMMIT;
        }

        // 4. No reservation found anywhere -> release user limit and ROLLBACK half-message
        log.warn("checkLocalTransaction ROLLBACK (no reservation found): orderNo={}, userId={}",
                orderNo, event.getUserId());
        safeReleaseUserLimit(event.getEventId(), event.getUserId(), event.getIdempotencyKey());
        return RocketMQLocalTransactionState.ROLLBACK;
    }

    private void checkAndMarkTierSoldOut(long tierId, boolean mergedMode, int ticketCount) {
        if (mergedMode && ticketCount == 1) {
            localCacheService.markSoldOut(tierId);
            return;
        }
        try {
            Result<Integer> remainingResult = inventoryFeignClient.getTierTotalRemainingStock(tierId);
            if (remainingResult != null
                    && remainingResult.isSuccess()
                    && remainingResult.getData() != null
                    && remainingResult.getData() <= 0) {
                localCacheService.markSoldOut(tierId);
            }
        } catch (Exception ex) {
            log.debug("Skipped soldOutCache check for tierId={} due to inventory call error: {}", tierId, ex.getMessage());
        }
    }

    private void safeReleaseUserLimit(long eventId, long userId, String idempotencyKey) {
        if (idempotencyKey == null || idempotencyKey.isBlank()) {
            return;
        }
        try {
            ticketRedisLuaExecutor.releaseUserLimit(eventId, userId, idempotencyKey);
        } catch (Exception ex) {
            log.error("Failed to release user limit: eventId={}, userId={}, idempotencyKey={}",
                    eventId, userId, idempotencyKey, ex);
        }
    }

    private GrabTxContext buildFallbackContext(Message msg) {
        OrderCreateTxEvent event = deserializeEvent(msg);
        if (event == null) {
            return null;
        }
        return GrabTxContext.builder()
                .eventId(event.getEventId())
                .tierId(event.getTierId())
                .userId(event.getUserId())
                .orderNo(event.getOrderNo())
                .idempotencyKey(event.getIdempotencyKey())
                .ticketCount(event.getTicketCount())
                .startBucket(event.getBucketNo())
                .bucketCount(DEFAULT_BUCKET_COUNT)
                .mergedMode(false)
                .traceId(event.getTraceId())
                .build();
    }

    private OrderCreateTxEvent deserializeEvent(Message msg) {
        if (msg == null || msg.getPayload() == null) {
            return null;
        }
        Object payload = msg.getPayload();
        if (payload instanceof OrderCreateTxEvent event) {
            return event;
        }
        try {
            if (payload instanceof byte[] bytes) {
                return objectMapper.readValue(new String(bytes, StandardCharsets.UTF_8), OrderCreateTxEvent.class);
            }
            if (payload instanceof String json) {
                return objectMapper.readValue(json, OrderCreateTxEvent.class);
            }
            return objectMapper.convertValue(payload, OrderCreateTxEvent.class);
        } catch (Exception ex) {
            log.error("Failed to deserialize OrderCreateTxEvent from transaction message", ex);
            return null;
        }
    }
}
