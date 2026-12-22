package com.ticket.inventory.service;

import com.github.benmanes.caffeine.cache.Cache;
import com.ticket.common.api.dto.EventTierSnapshotDTO;
import com.ticket.common.core.enums.EventStatus;
import com.ticket.common.core.exception.BizException;
import com.ticket.common.core.exception.ErrorCode;
import com.ticket.common.redis.key.RedisKeyBuilder;
import com.ticket.common.redis.lua.TicketRedisLuaExecutor;
import com.ticket.inventory.config.InventoryProperties;
import com.ticket.inventory.dto.EventDetailResponse;
import com.ticket.inventory.dto.StockSnapshotResponse;
import com.ticket.inventory.dto.WarmupResponse;
import com.ticket.inventory.entity.EventEntity;
import com.ticket.inventory.entity.TicketTierEntity;
import com.ticket.inventory.mapper.EventMapper;
import com.ticket.inventory.mapper.TicketStockBucketMapper;
import com.ticket.inventory.mapper.TicketTierMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

@Slf4j
@Service
public class StockWarmupAndQueryService {

    public static final String BUCKET_MODE_MULTI = "MULTI";
    public static final String BUCKET_MODE_MERGED = "MERGED";
    private static final long MIN_STOCK_TTL_SECONDS = 86_400L;

    private final EventMapper eventMapper;
    private final TicketTierMapper ticketTierMapper;
    private final TicketStockBucketMapper bucketMapper;
    private final StringRedisTemplate stringRedisTemplate;
    private final TicketRedisLuaExecutor luaExecutor;
    private final EventCacheService eventCacheService;
    private final Cache<Long, StockSnapshotResponse> stockSnapshotCache;
    private final InventoryProperties properties;

    public StockWarmupAndQueryService(
            EventMapper eventMapper,
            TicketTierMapper ticketTierMapper,
            TicketStockBucketMapper bucketMapper,
            StringRedisTemplate stringRedisTemplate,
            TicketRedisLuaExecutor luaExecutor,
            EventCacheService eventCacheService,
            @Qualifier("stockSnapshotCache") Cache<Long, StockSnapshotResponse> stockSnapshotCache,
            InventoryProperties properties) {
        this.eventMapper = eventMapper;
        this.ticketTierMapper = ticketTierMapper;
        this.bucketMapper = bucketMapper;
        this.stringRedisTemplate = stringRedisTemplate;
        this.luaExecutor = luaExecutor;
        this.eventCacheService = eventCacheService;
        this.stockSnapshotCache = stockSnapshotCache;
        this.properties = properties;
    }

    /**
     * Warm up event tier stocks into N buckets (default 16) in both MySQL and Redis,
     * set stock:mode:{tierId} = "MULTI", and mark event status ON_SALE (2). (AC-3.3)
     */
    @Transactional(rollbackFor = Exception.class)
    public WarmupResponse warmupEvent(Long eventId) {
        if (eventId == null || eventId <= 0) {
            throw new BizException(ErrorCode.BAD_REQUEST, "eventId 必须为正整数");
        }
        EventEntity event = eventMapper.selectByEventId(eventId);
        if (event == null) {
            throw new BizException(ErrorCode.EVENT_NOT_FOUND);
        }
        List<TicketTierEntity> tiers = ticketTierMapper.selectByEventId(eventId);
        if (tiers == null || tiers.isEmpty()) {
            throw new BizException(ErrorCode.TIER_NOT_FOUND, "演出下无可用票档");
        }

        Duration stockTtl = computeStockTtl(event.getSaleEndTime());
        int totalBuckets = 0;
        int totalWarmedStock = 0;

        List<Runnable> redisWarmupActions = new ArrayList<>();

        for (TicketTierEntity tier : tiers) {
            int bucketCount = (tier.getBucketCount() != null && tier.getBucketCount() > 0)
                    ? tier.getBucketCount()
                    : properties.getDefaultBucketCount();
            int totalStock = tier.getTotalStock() == null ? 0 : tier.getTotalStock();
            int base = totalStock / bucketCount;
            int remainder = totalStock % bucketCount;

            for (int bucketNo = 0; bucketNo < bucketCount; bucketNo++) {
                int bucketStock = base + (bucketNo < remainder ? 1 : 0);
                bucketMapper.upsertBucket(tier.getTierId(), bucketNo, bucketStock, bucketStock);

                String key = RedisKeyBuilder.stockKey(tier.getTierId(), bucketNo);
                String val = Integer.toString(bucketStock);
                redisWarmupActions.add(() -> stringRedisTemplate.opsForValue().set(key, val, stockTtl));
                totalBuckets++;
                totalWarmedStock += bucketStock;
            }

            String modeKey = RedisKeyBuilder.tierBucketModeKey(tier.getTierId());
            redisWarmupActions.add(() -> stringRedisTemplate.opsForValue().set(modeKey, BUCKET_MODE_MULTI, stockTtl));
        }

        eventMapper.updateStatusByEventId(eventId, EventStatus.ON_SALE.getCode());
        eventCacheService.enqueueCacheInvalidateOutbox(eventId, "EVENT_WARMED_UP");

        TransactionAfterCommitSupport.runAfterCommit(() -> {
            redisWarmupActions.forEach(Runnable::run);
            eventCacheService.invalidateRedisAndLocal(eventId);
            stockSnapshotCache.invalidate(eventId);
        });

        log.info("Warmed up eventId={}, tiers={}, buckets={}, totalStock={}",
                eventId, tiers.size(), totalBuckets, totalWarmedStock);

        return WarmupResponse.builder()
                .eventId(eventId)
                .warmedTiers(tiers.size())
                .totalBuckets(totalBuckets)
                .totalWarmedStock(totalWarmedStock)
                .build();
    }

    /**
     * Dynamic stock snapshot with independent 1s TTL Caffeine short cache + Cluster-safe single-key GETs (AC-3.3, BUG-06).
     */
    public StockSnapshotResponse getStockSnapshot(Long eventId) {
        StockSnapshotResponse cached = stockSnapshotCache.getIfPresent(eventId);
        if (cached != null) {
            return cached;
        }

        EventDetailResponse eventDetail = eventCacheService.getEventDetail(eventId);
        List<EventDetailResponse.TierDetailDTO> tiers = eventDetail.getTiers() == null
                ? List.of()
                : eventDetail.getTiers();

        List<StockSnapshotResponse.TierStockSnapshotDTO> tierSnapshots = new ArrayList<>(tiers.size());
        for (EventDetailResponse.TierDetailDTO tier : tiers) {
            int bucketCount = (tier.getBucketCount() != null && tier.getBucketCount() > 0)
                    ? tier.getBucketCount()
                    : properties.getDefaultBucketCount();
            int remaining = readTierRemainingClusterSafe(tier.getTierId(), bucketCount);

            int totalStock = tier.getTotalStock() == null ? 0 : tier.getTotalStock();
            String status = resolveStockStatus(remaining, totalStock);
            tierSnapshots.add(StockSnapshotResponse.TierStockSnapshotDTO.builder()
                    .tierId(tier.getTierId())
                    .tierName(tier.getTierName())
                    .remainingStock(remaining)
                    .stockStatus(status)
                    .build());
        }

        StockSnapshotResponse response = StockSnapshotResponse.builder()
                .eventId(eventId)
                .tiers(tierSnapshots)
                .build();
        stockSnapshotCache.put(eventId, response);
        return response;
    }

    /**
     * Internal contract: InventoryFeignClient.getTierSnapshot
     */
    public EventTierSnapshotDTO getTierSnapshot(Long tierId) {
        if (tierId == null || tierId <= 0) {
            throw new BizException(ErrorCode.BAD_REQUEST, "tierId 必须为正整数");
        }
        TicketTierEntity tier = ticketTierMapper.selectByTierId(tierId);
        if (tier == null) {
            throw new BizException(ErrorCode.TIER_NOT_FOUND);
        }
        EventEntity event = eventMapper.selectByEventId(tier.getEventId());
        if (event == null) {
            throw new BizException(ErrorCode.EVENT_NOT_FOUND);
        }
        return EventTierSnapshotDTO.builder()
                .eventId(event.getEventId())
                .tierId(tier.getTierId())
                .eventTitle(event.getTitle())
                .tierName(tier.getTierName())
                .priceFen(tier.getPriceFen())
                .perUserLimit(event.getPerUserLimit())
                .bucketCount(tier.getBucketCount())
                .eventStatus(event.getStatus())
                .saleStartTime(event.getSaleStartTime())
                .saleEndTime(event.getSaleEndTime())
                .build();
    }

    /**
     * Internal contract: InventoryFeignClient.getTierTotalRemainingStock
     */
    public Integer getTierTotalRemainingStock(Long tierId) {
        if (tierId == null || tierId <= 0) {
            throw new BizException(ErrorCode.BAD_REQUEST, "tierId 必须为正整数");
        }
        TicketTierEntity tier = ticketTierMapper.selectByTierId(tierId);
        if (tier == null) {
            throw new BizException(ErrorCode.TIER_NOT_FOUND);
        }
        int bucketCount = (tier.getBucketCount() != null && tier.getBucketCount() > 0)
                ? tier.getBucketCount()
                : properties.getDefaultBucketCount();

        return readTierRemainingClusterSafe(tierId, bucketCount);
    }

    /**
     * Cluster-safe remaining stock lookup (BUG-06 fix): uses TicketRedisLuaExecutor.sumBucketStocks
     * (single-key GET per bucket, never cross-slot multiGet). Falls back to DB only when unwarmed.
     */
    private int readTierRemainingClusterSafe(long tierId, int bucketCount) {
        String mode = stringRedisTemplate.opsForValue().get(RedisKeyBuilder.tierBucketModeKey(tierId));
        if (mode == null || mode.isBlank()) {
            Integer dbSum = bucketMapper.sumAvailableStockByTierId(tierId);
            return dbSum == null ? 0 : Math.max(0, dbSum);
        }
        return luaExecutor.sumBucketStocks(tierId, bucketCount);
    }

    public static String resolveStockStatus(int remaining, int totalStock) {
        if (remaining <= 0) {
            return StockSnapshotResponse.STATUS_SOLD_OUT;
        }
        if (totalStock > 0 && remaining * 100L <= totalStock * 5L) {
            return StockSnapshotResponse.STATUS_TIGHT;
        }
        return StockSnapshotResponse.STATUS_AVAILABLE;
    }

    private Duration computeStockTtl(LocalDateTime saleEndTime) {
        if (saleEndTime == null) {
            return Duration.ofSeconds(MIN_STOCK_TTL_SECONDS);
        }
        Duration untilEndPlusOneDay = Duration.between(LocalDateTime.now(), saleEndTime.plusHours(24));
        if (untilEndPlusOneDay.getSeconds() < MIN_STOCK_TTL_SECONDS) {
            return Duration.ofSeconds(MIN_STOCK_TTL_SECONDS);
        }
        return untilEndPlusOneDay;
    }
}
