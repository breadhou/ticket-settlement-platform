package com.ticket.order.service;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.ticket.common.api.client.InventoryFeignClient;
import com.ticket.common.api.dto.EventTierSnapshotDTO;
import com.ticket.common.core.exception.BizException;
import com.ticket.common.core.exception.ErrorCode;
import com.ticket.common.core.result.Result;
import com.ticket.common.redis.key.RedisKeyBuilder;
import com.ticket.order.config.OrderProperties;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.util.concurrent.TimeUnit;

/**
 * Local Caffeine caches protecting downstream Redis/RocketMQ/Inventory on the hot grab path:
 * 1. soldOutCache (TTL 1s): local sold-out barrier short-circuiting requests when a tier hits 0 stock.
 * 2. tierSnapshotCache (TTL 3s): short-lived metadata cache for ticket tier price/limit/bucketCount.
 * 3. bucketModeCache (TTL 1s): local cache for Redis stock:mode:{tierId} (MULTI/MERGED) eliminating per-grab RTT.
 */
@Slf4j
@Service
public class OrderLocalCacheService {

    public static final String BUCKET_MODE_MERGED = "MERGED";
    public static final String BUCKET_MODE_MULTI = "MULTI";

    private final InventoryFeignClient inventoryFeignClient;
    private final StringRedisTemplate stringRedisTemplate;
    private final Cache<Long, Boolean> soldOutCache;
    private final Cache<Long, EventTierSnapshotDTO> tierSnapshotCache;
    private final Cache<Long, String> bucketModeCache;

    public OrderLocalCacheService(InventoryFeignClient inventoryFeignClient,
                                  StringRedisTemplate stringRedisTemplate,
                                  OrderProperties properties) {
        this.inventoryFeignClient = inventoryFeignClient;
        this.stringRedisTemplate = stringRedisTemplate;
        this.soldOutCache = Caffeine.newBuilder()
                .maximumSize(10_000)
                .expireAfterWrite(properties.getSoldOutCacheTtlMillis(), TimeUnit.MILLISECONDS)
                .build();
        this.tierSnapshotCache = Caffeine.newBuilder()
                .maximumSize(2_000)
                .expireAfterWrite(properties.getTierCacheTtlSeconds(), TimeUnit.SECONDS)
                .build();
        this.bucketModeCache = Caffeine.newBuilder()
                .maximumSize(2_000)
                .expireAfterWrite(properties.getBucketModeCacheTtlMillis(), TimeUnit.MILLISECONDS)
                .build();
    }

    public boolean isSoldOut(Long tierId) {
        if (tierId == null) {
            return false;
        }
        return Boolean.TRUE.equals(soldOutCache.getIfPresent(tierId));
    }

    public void markSoldOut(Long tierId) {
        if (tierId != null) {
            soldOutCache.put(tierId, Boolean.TRUE);
            log.info("Activated 1s local sold-out barrier for tierId={}", tierId);
        }
    }

    public void clearSoldOut(Long tierId) {
        if (tierId != null) {
            soldOutCache.invalidate(tierId);
        }
    }

    /**
     * Checks whether the tier has entered tail-stock MERGED mode, backed by a 1s local Caffeine cache
     * to avoid an extra Redis GET RTT on every grab request.
     */
    public boolean isMergedBucketMode(Long tierId) {
        if (tierId == null) {
            return false;
        }
        String cached = bucketModeCache.getIfPresent(tierId);
        if (cached != null) {
            return BUCKET_MODE_MERGED.equalsIgnoreCase(cached);
        }
        String raw = stringRedisTemplate.opsForValue().get(RedisKeyBuilder.tierBucketModeKey(tierId));
        String normalized = BUCKET_MODE_MERGED.equalsIgnoreCase(raw) ? BUCKET_MODE_MERGED : BUCKET_MODE_MULTI;
        bucketModeCache.put(tierId, normalized);
        return BUCKET_MODE_MERGED.equals(normalized);
    }

    public void evictBucketMode(Long tierId) {
        if (tierId != null) {
            bucketModeCache.invalidate(tierId);
        }
    }

    public EventTierSnapshotDTO getTierSnapshot(Long tierId) {
        EventTierSnapshotDTO cached = tierSnapshotCache.getIfPresent(tierId);
        if (cached != null) {
            return cached;
        }
        Result<EventTierSnapshotDTO> result = inventoryFeignClient.getTierSnapshot(tierId);
        if (result == null) {
            throw new BizException(ErrorCode.SERVICE_UNAVAILABLE, "获取票档元数据失败");
        }
        if (!result.isSuccess() || result.getData() == null) {
            if (result.getCode() == ErrorCode.TIER_NOT_FOUND.getCode()) {
                throw new BizException(ErrorCode.TIER_NOT_FOUND, result.getMessage());
            }
            if (result.getCode() == ErrorCode.EVENT_NOT_FOUND.getCode()) {
                throw new BizException(ErrorCode.EVENT_NOT_FOUND, result.getMessage());
            }
            throw new BizException(ErrorCode.TIER_NOT_FOUND,
                    result.getMessage() != null ? result.getMessage() : ErrorCode.TIER_NOT_FOUND.getMessage());
        }
        EventTierSnapshotDTO snapshot = result.getData();
        tierSnapshotCache.put(tierId, snapshot);
        return snapshot;
    }
}
