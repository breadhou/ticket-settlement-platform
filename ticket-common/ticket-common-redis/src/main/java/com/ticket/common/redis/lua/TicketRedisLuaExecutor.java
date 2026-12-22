package com.ticket.common.redis.lua;

import com.ticket.common.redis.key.RedisKeyBuilder;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Strongly-typed Redis Lua script executor for ticket limit reservation, bucket deduction,
 * transaction reservation check, and idempotent rollback.
 */
public class TicketRedisLuaExecutor {

    public static final long DEFAULT_TTL_SECONDS = 86_400L;

    private final StringRedisTemplate stringRedisTemplate;
    private final LuaScriptLoader scriptLoader;

    public TicketRedisLuaExecutor(StringRedisTemplate stringRedisTemplate) {
        this(stringRedisTemplate, new LuaScriptLoader());
    }

    public TicketRedisLuaExecutor(StringRedisTemplate stringRedisTemplate, LuaScriptLoader scriptLoader) {
        this.stringRedisTemplate = Objects.requireNonNull(stringRedisTemplate, "stringRedisTemplate must not be null");
        this.scriptLoader = Objects.requireNonNull(scriptLoader, "scriptLoader must not be null");
    }

    public LimitReserveResult reserveUserLimit(
            long eventId, long userId, String idempotencyKey, int buyCount, int maxLimit, long ttlSeconds) {
        String limitKey = RedisKeyBuilder.limitKey(eventId, userId);
        Long res = stringRedisTemplate.execute(
                scriptLoader.getLimitReserveScript(),
                Collections.singletonList(limitKey),
                idempotencyKey,
                Integer.toString(buyCount),
                Integer.toString(maxLimit),
                Long.toString(ttlSeconds > 0 ? ttlSeconds : DEFAULT_TTL_SECONDS)
        );
        return LimitReserveResult.fromCode(res);
    }

    public boolean releaseUserLimit(long eventId, long userId, String idempotencyKey) {
        String limitKey = RedisKeyBuilder.limitKey(eventId, userId);
        Long res = stringRedisTemplate.execute(
                scriptLoader.getLimitReleaseScript(),
                Collections.singletonList(limitKey),
                idempotencyKey
        );
        return res != null && res == 1L;
    }

    public BucketDeductResult deductBucketStock(
            long tierId, int bucketNo, String orderNo, int buyCount, long userId, long ttlSeconds) {
        String stockKey = RedisKeyBuilder.stockKey(tierId, bucketNo);
        String resvKey = RedisKeyBuilder.reservationKey(tierId, bucketNo, orderNo);
        Long res = stringRedisTemplate.execute(
                scriptLoader.getBucketDeductScript(),
                List.of(stockKey, resvKey),
                Integer.toString(buyCount),
                Long.toString(userId),
                Long.toString(ttlSeconds > 0 ? ttlSeconds : DEFAULT_TTL_SECONDS)
        );
        return BucketDeductResult.fromCode(res);
    }

    public boolean rollbackBucketStock(long tierId, int bucketNo, String orderNo) {
        String stockKey = RedisKeyBuilder.stockKey(tierId, bucketNo);
        String resvKey = RedisKeyBuilder.reservationKey(tierId, bucketNo, orderNo);
        Long res = stringRedisTemplate.execute(
                scriptLoader.getBucketRollbackScript(),
                List.of(stockKey, resvKey)
        );
        return res != null && res == 1L;
    }

    /**
     * Checks whether a bucket reservation voucher exists (used by RocketMQ checkLocalTransaction).
     */
    public boolean hasReservation(long tierId, int bucketNo, String orderNo) {
        String resvKey = RedisKeyBuilder.reservationKey(tierId, bucketNo, orderNo);
        return Boolean.TRUE.equals(stringRedisTemplate.hasKey(resvKey));
    }

    /**
     * Redis Cluster-safe multi-bucket stock reader (BUG-06 fix).
     * Reads each bucket with a single-key GET to avoid CROSSSLOT errors across distinct {tierId_bucketNo} hash tags.
     */
    public Map<Integer, Integer> getBucketStocks(long tierId, int bucketCount) {
        if (bucketCount <= 0) {
            return Collections.emptyMap();
        }
        Map<Integer, Integer> stocks = new LinkedHashMap<>(bucketCount);
        for (int bucketNo = 0; bucketNo < bucketCount; bucketNo++) {
            String key = RedisKeyBuilder.stockKey(tierId, bucketNo);
            String val = stringRedisTemplate.opsForValue().get(key);
            stocks.put(bucketNo, parseNonNegativeStock(val));
        }
        return stocks;
    }

    /**
     * Redis Cluster-safe total remaining stock aggregator across all buckets of a tier (BUG-06 fix).
     */
    public int sumBucketStocks(long tierId, int bucketCount) {
        int total = 0;
        for (Integer count : getBucketStocks(tierId, bucketCount).values()) {
            total += count;
        }
        return total;
    }

    private int parseNonNegativeStock(String raw) {
        if (raw == null || raw.isBlank()) {
            return 0;
        }
        try {
            return Math.max(0, Integer.parseInt(raw.trim()));
        } catch (NumberFormatException ex) {
            return 0;
        }
    }
}
