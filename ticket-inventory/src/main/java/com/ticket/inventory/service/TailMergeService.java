package com.ticket.inventory.service;

import com.ticket.common.core.enums.EventStatus;
import com.ticket.common.redis.key.RedisKeyBuilder;
import com.ticket.common.redis.lua.TicketRedisLuaExecutor;
import com.ticket.inventory.config.InventoryMetrics;
import com.ticket.inventory.config.InventoryProperties;
import com.ticket.inventory.entity.TicketTierEntity;
import com.ticket.inventory.mapper.TicketTierMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * Tail-stock anti-underselling merge job (AC-3.5, BUG-06, BUG-07).
 * - Uses TicketRedisLuaExecutor.getBucketStocks/sumBucketStocks (single-key GET, never cross-slot multiGet).
 * - For MULTI tiers below threshold, drains buckets 1..N-1 into bucket 0 (Redis + DB) and marks MERGED.
 * - For already-MERGED tiers, continuously sweeps any residual stock returned to buckets 1..N-1
 *   (e.g. from delayed order close/cancel rollbacks) back into bucket 0.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class TailMergeService {

    /**
     * Single-key Lua script preserving TTL and avoiding lost updates under concurrent bucket_deduct.lua.
     */
    private static final DefaultRedisScript<Long> DRAIN_BUCKET_SCRIPT = new DefaultRedisScript<>(
            "local v = tonumber(redis.call('GET', KEYS[1]) or '0') " +
            "if v and v > 0 then " +
            "  redis.call('DECRBY', KEYS[1], v) " +
            "  return v " +
            "end " +
            "return 0",
            Long.class);

    private final TicketTierMapper ticketTierMapper;
    private final TailMergeDbExecutor tailMergeDbExecutor;
    private final StringRedisTemplate stringRedisTemplate;
    private final TicketRedisLuaExecutor luaExecutor;
    private final RedissonClient redissonClient;
    private final InventoryProperties properties;
    private final InventoryMetrics inventoryMetrics;

    @Scheduled(fixedDelayString = "${ticket.inventory.tail-merge-fixed-delay-ms:2000}")
    public void scanAndMergeTailStock() {
        List<TicketTierEntity> tiers = ticketTierMapper.selectTiersByEventStatus(EventStatus.ON_SALE.getCode());
        if (tiers == null || tiers.isEmpty()) {
            return;
        }
        for (TicketTierEntity tier : tiers) {
            try {
                tryMergeTier(tier);
            } catch (Exception ex) {
                log.error("Tail stock merge failed for tierId={}", tier.getTierId(), ex);
            }
        }
    }

    /**
     * Attempts to merge a MULTI tier below threshold, OR sweep residual stock from non-0 buckets
     * back into bucket 0 if the tier is already in MERGED mode.
     *
     * @return true if stock was merged/swept into bucket 0
     */
    public boolean tryMergeTier(TicketTierEntity tier) {
        if (tier == null || tier.getTierId() == null) {
            return false;
        }
        long tierId = tier.getTierId();
        int bucketCount = (tier.getBucketCount() != null && tier.getBucketCount() > 0)
                ? tier.getBucketCount()
                : properties.getDefaultBucketCount();
        if (bucketCount <= 1) {
            return false;
        }

        String modeKey = RedisKeyBuilder.tierBucketModeKey(tierId);
        String mode = stringRedisTemplate.opsForValue().get(modeKey);

        if (StockWarmupAndQueryService.BUCKET_MODE_MERGED.equals(mode)) {
            return sweepMergedResiduals(tierId, bucketCount);
        }
        if (!StockWarmupAndQueryService.BUCKET_MODE_MULTI.equals(mode)) {
            return false;
        }

        int totalStock = tier.getTotalStock() == null ? 0 : tier.getTotalStock();
        int threshold = Math.max(
                properties.getTailMergeMinThreshold(),
                (int) ((long) totalStock * properties.getTailMergePercent() / 100L));

        int totalAvailable = sumRedisBuckets(tierId, bucketCount);
        if (totalAvailable <= 0 || totalAvailable > threshold) {
            return false;
        }

        String lockKey = "lock:tail-merge:{" + tierId + "}";
        RLock lock = redissonClient.getLock(lockKey);
        boolean locked = false;
        try {
            locked = lock.tryLock(0L, properties.getLockLeaseSeconds(), TimeUnit.SECONDS);
            if (!locked) {
                return false;
            }

            // Double-check mode under distributed lock
            mode = stringRedisTemplate.opsForValue().get(modeKey);
            if (!StockWarmupAndQueryService.BUCKET_MODE_MULTI.equals(mode)) {
                return false;
            }

            totalAvailable = sumRedisBuckets(tierId, bucketCount);
            if (totalAvailable <= 0 || totalAvailable > threshold) {
                return false;
            }

            long movedRedis = drainNonZeroRedisBucketsToZero(tierId, bucketCount);
            int movedDb = tailMergeDbExecutor.mergeBucketsToZeroInDb(tierId);

            stringRedisTemplate.opsForValue().set(modeKey, StockWarmupAndQueryService.BUCKET_MODE_MERGED);
            inventoryMetrics.recordBucketBorrow();

            log.info("Tail-stock merged to bucket 0: tierId={}, threshold={}, movedRedis={}, movedDb={}",
                    tierId, threshold, movedRedis, movedDb);
            return true;
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            log.warn("Interrupted while acquiring tail-merge lock for tierId={}", tierId);
            return false;
        } finally {
            if (locked && lock.isHeldByCurrentThread()) {
                lock.unlock();
            }
        }
    }

    /**
     * Sweeps residual stock returned to non-0 buckets after a tier is already MERGED (BUG-07).
     */
    private boolean sweepMergedResiduals(long tierId, int bucketCount) {
        if (!hasNonZeroRedisResidual(tierId, bucketCount)) {
            return false;
        }

        String lockKey = "lock:tail-merge:{" + tierId + "}";
        RLock lock = redissonClient.getLock(lockKey);
        boolean locked = false;
        try {
            locked = lock.tryLock(0L, properties.getLockLeaseSeconds(), TimeUnit.SECONDS);
            if (!locked) {
                return false;
            }

            long movedRedis = drainNonZeroRedisBucketsToZero(tierId, bucketCount);
            int movedDb = tailMergeDbExecutor.mergeBucketsToZeroInDb(tierId);
            if (movedRedis > 0L || movedDb > 0) {
                inventoryMetrics.recordBucketBorrow();
                log.info("Swept MERGED residual stock back to bucket 0: tierId={}, movedRedis={}, movedDb={}",
                        tierId, movedRedis, movedDb);
                return true;
            }
            return false;
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            log.warn("Interrupted while acquiring residual sweep lock for tierId={}", tierId);
            return false;
        } finally {
            if (locked && lock.isHeldByCurrentThread()) {
                lock.unlock();
            }
        }
    }

    private boolean hasNonZeroRedisResidual(long tierId, int bucketCount) {
        Map<Integer, Integer> stocks = luaExecutor.getBucketStocks(tierId, bucketCount);
        for (Map.Entry<Integer, Integer> entry : stocks.entrySet()) {
            if (entry.getKey() != null && entry.getKey() > 0
                    && entry.getValue() != null && entry.getValue() > 0) {
                return true;
            }
        }
        return false;
    }

    private long drainNonZeroRedisBucketsToZero(long tierId, int bucketCount) {
        long movedRedis = 0L;
        for (int bucketNo = 1; bucketNo < bucketCount; bucketNo++) {
            String bucketKey = RedisKeyBuilder.stockKey(tierId, bucketNo);
            Long drained = stringRedisTemplate.execute(
                    DRAIN_BUCKET_SCRIPT,
                    Collections.singletonList(bucketKey));
            if (drained != null && drained > 0L) {
                movedRedis += drained;
            }
        }
        if (movedRedis > 0L) {
            stringRedisTemplate.opsForValue().increment(RedisKeyBuilder.stockKey(tierId, 0), movedRedis);
        }
        return movedRedis;
    }

    private int sumRedisBuckets(long tierId, int bucketCount) {
        return luaExecutor.sumBucketStocks(tierId, bucketCount);
    }
}
