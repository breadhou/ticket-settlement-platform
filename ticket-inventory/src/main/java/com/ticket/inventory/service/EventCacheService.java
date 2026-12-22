package com.ticket.inventory.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.benmanes.caffeine.cache.Cache;
import com.ticket.common.core.enums.OutboxStatus;
import com.ticket.common.core.exception.BizException;
import com.ticket.common.core.exception.ErrorCode;
import com.ticket.common.mq.constants.MqTopicConstants;
import com.ticket.common.mq.event.CacheInvalidateEvent;
import com.ticket.common.mq.trace.TraceIdMqHelper;
import com.ticket.inventory.config.InventoryProperties;
import com.ticket.inventory.dto.EventDetailResponse;
import com.ticket.inventory.dto.EventUpdateRequest;
import com.ticket.inventory.entity.EventEntity;
import com.ticket.inventory.entity.OutboxMessageEntity;
import com.ticket.inventory.entity.TicketTierEntity;
import com.ticket.inventory.mapper.EventMapper;
import com.ticket.inventory.mapper.OutboxMessageMapper;
import com.ticket.inventory.mapper.TicketTierMapper;
import com.ticket.common.redis.key.RedisKeyBuilder;
import lombok.extern.slf4j.Slf4j;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;

@Slf4j
@Service
public class EventCacheService {

    public static final String NULL_SENTINEL = "NULL";
    public static final String BIZ_TYPE_CACHE_INVALIDATE = "CACHE_INVALIDATE";

    private final Cache<Long, EventDetailResponse> eventDetailCache;
    private final StringRedisTemplate stringRedisTemplate;
    private final RedissonClient redissonClient;
    private final EventMapper eventMapper;
    private final TicketTierMapper ticketTierMapper;
    private final OutboxMessageMapper outboxMessageMapper;
    private final ObjectMapper objectMapper;
    private final InventoryProperties properties;

    public EventCacheService(
            @Qualifier("eventDetailCache") Cache<Long, EventDetailResponse> eventDetailCache,
            StringRedisTemplate stringRedisTemplate,
            RedissonClient redissonClient,
            EventMapper eventMapper,
            TicketTierMapper ticketTierMapper,
            OutboxMessageMapper outboxMessageMapper,
            ObjectMapper objectMapper,
            InventoryProperties properties) {
        this.eventDetailCache = eventDetailCache;
        this.stringRedisTemplate = stringRedisTemplate;
        this.redissonClient = redissonClient;
        this.eventMapper = eventMapper;
        this.ticketTierMapper = ticketTierMapper;
        this.outboxMessageMapper = outboxMessageMapper;
        this.objectMapper = objectMapper;
        this.properties = properties;
    }

    /**
     * Multi-level read path (AC-3.1):
     * L1 Caffeine (30s) -> L2 Redis (600s + random 0..120s jitter / "NULL" sentinel 60s)
     * -> Redisson mutex lock + double-check -> MySQL.
     */
    public EventDetailResponse getEventDetail(Long eventId) {
        if (eventId == null || eventId <= 0) {
            throw new BizException(ErrorCode.BAD_REQUEST, "eventId 必须为正整数");
        }

        // L1: Caffeine local cache
        EventDetailResponse local = eventDetailCache.getIfPresent(eventId);
        if (local != null) {
            return local;
        }

        // L2: Redis distributed cache
        String detailKey = RedisKeyBuilder.eventDetailKey(eventId);
        EventDetailResponse fromRedis = readFromRedis(eventId, detailKey);
        if (fromRedis != null) {
            return fromRedis;
        }

        // Mutex lock to prevent cache breakdown (stampede)
        RLock lock = redissonClient.getLock(RedisKeyBuilder.eventLockKey(eventId));
        boolean locked = false;
        try {
            locked = lock.tryLock(
                    properties.getLockWaitSeconds(),
                    properties.getLockLeaseSeconds(),
                    TimeUnit.SECONDS);
            if (!locked) {
                EventDetailResponse retry = readFromRedis(eventId, detailKey);
                if (retry != null) {
                    return retry;
                }
                throw new BizException(ErrorCode.TOO_MANY_REQUESTS, "演出详情加载繁忙，请稍后重试");
            }

            // Double-check L1 & L2 under lock
            local = eventDetailCache.getIfPresent(eventId);
            if (local != null) {
                return local;
            }
            fromRedis = readFromRedis(eventId, detailKey);
            if (fromRedis != null) {
                return fromRedis;
            }

            // Fallback to MySQL
            EventEntity event = eventMapper.selectByEventId(eventId);
            if (event == null) {
                stringRedisTemplate.opsForValue().set(
                        detailKey,
                        NULL_SENTINEL,
                        Duration.ofSeconds(properties.getCacheNullTtlSeconds()));
                throw new BizException(ErrorCode.EVENT_NOT_FOUND);
            }

            List<TicketTierEntity> tiers = ticketTierMapper.selectByEventId(eventId);
            EventDetailResponse response = toEventDetailResponse(event, tiers);

            long jitter = properties.getCacheDetailJitterSeconds() > 0
                    ? ThreadLocalRandom.current().nextInt(properties.getCacheDetailJitterSeconds() + 1)
                    : 0L;
            long ttlSeconds = properties.getCacheDetailTtlSeconds() + jitter;
            writeJsonToRedis(detailKey, response, ttlSeconds);
            eventDetailCache.put(eventId, response);
            return response;
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new BizException(ErrorCode.SERVICE_UNAVAILABLE, "获取演出详情锁被中断");
        } finally {
            if (locked && lock.isHeldByCurrentThread()) {
                lock.unlock();
            }
        }
    }

    /**
     * Admin update event metadata + write TOPIC_CACHE_INVALIDATE Outbox in same DB tx + delete Redis/local cache (AC-3.2).
     */
    @Transactional(rollbackFor = Exception.class)
    public EventDetailResponse updateEvent(Long eventId, EventUpdateRequest request) {
        if (eventId == null || eventId <= 0 || request == null) {
            throw new BizException(ErrorCode.BAD_REQUEST);
        }

        EventEntity existing = eventMapper.selectByEventId(eventId);
        if (existing == null) {
            throw new BizException(ErrorCode.EVENT_NOT_FOUND);
        }

        if (request.getTitle() != null) {
            existing.setTitle(request.getTitle());
        }
        if (request.getVenue() != null) {
            existing.setVenue(request.getVenue());
        }
        if (request.getCity() != null) {
            existing.setCity(request.getCity());
        }
        if (request.getShowTime() != null) {
            existing.setShowTime(request.getShowTime());
        }
        if (request.getSaleStartTime() != null) {
            existing.setSaleStartTime(request.getSaleStartTime());
        }
        if (request.getSaleEndTime() != null) {
            existing.setSaleEndTime(request.getSaleEndTime());
        }
        if (request.getPerUserLimit() != null) {
            existing.setPerUserLimit(request.getPerUserLimit());
        }
        if (request.getStatus() != null) {
            existing.setStatus(request.getStatus());
        }
        existing.setUpdatedAt(LocalDateTime.now());
        eventMapper.updateById(existing);

        enqueueCacheInvalidateOutbox(eventId, "EVENT_UPDATED");

        // Delete Redis cache & invalidate local Caffeine immediately after tx commit
        TransactionAfterCommitSupport.runAfterCommit(() -> invalidateRedisAndLocal(eventId));

        List<TicketTierEntity> tiers = ticketTierMapper.selectByEventId(eventId);
        return toEventDetailResponse(existing, tiers);
    }

    public void enqueueCacheInvalidateOutbox(Long eventId, String reason) {
        String traceId = TraceIdMqHelper.currentTraceIdOrGenerate();
        CacheInvalidateEvent event = CacheInvalidateEvent.builder()
                .eventId(eventId)
                .reason(reason)
                .traceId(traceId)
                .timestamp(System.currentTimeMillis())
                .build();
        String payload = toJson(event);
        LocalDateTime now = LocalDateTime.now();
        OutboxMessageEntity outbox = OutboxMessageEntity.builder()
                .msgId(UUID.randomUUID().toString().replace("-", ""))
                .bizType(BIZ_TYPE_CACHE_INVALIDATE)
                .bizKey(String.valueOf(eventId))
                .topic(MqTopicConstants.TOPIC_CACHE_INVALIDATE)
                .tag("")
                .payload(payload)
                .traceId(traceId)
                .status(OutboxStatus.PENDING.getCode())
                .retryCount(0)
                .nextRetryTime(now)
                .createdAt(now)
                .updatedAt(now)
                .build();
        outboxMessageMapper.insert(outbox);
    }

    public void invalidateRedisAndLocal(Long eventId) {
        stringRedisTemplate.delete(RedisKeyBuilder.eventDetailKey(eventId));
        eventDetailCache.invalidate(eventId);
        log.info("Invalidated Redis and local event cache for eventId={}", eventId);
    }

    public void evictLocalCache(Long eventId) {
        if (eventId != null) {
            eventDetailCache.invalidate(eventId);
            log.info("Evicted Caffeine local cache for eventId={}", eventId);
        }
    }

    private EventDetailResponse readFromRedis(Long eventId, String detailKey) {
        String cached = stringRedisTemplate.opsForValue().get(detailKey);
        if (cached == null || cached.isBlank()) {
            return null;
        }
        if (NULL_SENTINEL.equals(cached)) {
            throw new BizException(ErrorCode.EVENT_NOT_FOUND);
        }
        try {
            EventDetailResponse response = objectMapper.readValue(cached, EventDetailResponse.class);
            eventDetailCache.put(eventId, response);
            return response;
        } catch (JsonProcessingException ex) {
            log.warn("Failed to parse cached event detail for eventId={}, deleting corrupted entry", eventId, ex);
            stringRedisTemplate.delete(detailKey);
            return null;
        }
    }

    private void writeJsonToRedis(String key, Object value, long ttlSeconds) {
        stringRedisTemplate.opsForValue().set(key, toJson(value), Duration.ofSeconds(ttlSeconds));
    }

    private String toJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("JSON serialization failed", ex);
        }
    }

    private EventDetailResponse toEventDetailResponse(EventEntity event, List<TicketTierEntity> tiers) {
        List<EventDetailResponse.TierDetailDTO> tierDtos = tiers == null ? List.of() : tiers.stream()
                .map(t -> EventDetailResponse.TierDetailDTO.builder()
                        .tierId(t.getTierId())
                        .tierName(t.getTierName())
                        .priceFen(t.getPriceFen())
                        .totalStock(t.getTotalStock())
                        .bucketCount(t.getBucketCount())
                        .build())
                .toList();
        return EventDetailResponse.builder()
                .eventId(event.getEventId())
                .title(event.getTitle())
                .venue(event.getVenue())
                .city(event.getCity())
                .showTime(event.getShowTime())
                .saleStartTime(event.getSaleStartTime())
                .saleEndTime(event.getSaleEndTime())
                .perUserLimit(event.getPerUserLimit())
                .status(event.getStatus())
                .tiers(tierDtos)
                .build();
    }
}
