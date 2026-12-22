package com.ticket.inventory.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.ticket.common.core.exception.BizException;
import com.ticket.common.core.exception.ErrorCode;
import com.ticket.common.mq.constants.MqTopicConstants;
import com.ticket.common.redis.key.RedisKeyBuilder;
import com.ticket.inventory.config.InventoryProperties;
import com.ticket.inventory.dto.EventDetailResponse;
import com.ticket.inventory.dto.EventUpdateRequest;
import com.ticket.inventory.entity.EventEntity;
import com.ticket.inventory.entity.OutboxMessageEntity;
import com.ticket.inventory.entity.TicketTierEntity;
import com.ticket.inventory.mapper.EventMapper;
import com.ticket.inventory.mapper.OutboxMessageMapper;
import com.ticket.inventory.mapper.TicketTierMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class EventCacheServiceTest {

    @Mock
    private StringRedisTemplate stringRedisTemplate;
    @Mock
    private ValueOperations<String, String> valueOperations;
    @Mock
    private RedissonClient redissonClient;
    @Mock
    private RLock rLock;
    @Mock
    private EventMapper eventMapper;
    @Mock
    private TicketTierMapper ticketTierMapper;
    @Mock
    private OutboxMessageMapper outboxMessageMapper;

    private Cache<Long, EventDetailResponse> localCache;
    private ObjectMapper objectMapper;
    private EventCacheService service;

    @BeforeEach
    void setUp() {
        localCache = Caffeine.newBuilder().expireAfterWrite(Duration.ofSeconds(30)).maximumSize(100).build();
        objectMapper = new ObjectMapper().registerModule(new JavaTimeModule());
        InventoryProperties props = new InventoryProperties();
        service = new EventCacheService(
                localCache, stringRedisTemplate, redissonClient,
                eventMapper, ticketTierMapper, outboxMessageMapper, objectMapper, props);
    }

    @Test
    void localCacheHitSkipsRedisAndDb() {
        EventDetailResponse cached = EventDetailResponse.builder().eventId(1001L).title("演唱会").build();
        localCache.put(1001L, cached);

        EventDetailResponse result = service.getEventDetail(1001L);

        assertEquals("演唱会", result.getTitle());
        verifyNoInteractions(stringRedisTemplate, redissonClient, eventMapper);
    }

    @Test
    void redisNullSentinelThrowsEventNotFoundWithoutLockOrDb() {
        when(stringRedisTemplate.opsForValue()).thenReturn(valueOperations);
        when(valueOperations.get(RedisKeyBuilder.eventDetailKey(9999L))).thenReturn("NULL");

        BizException ex = assertThrows(BizException.class, () -> service.getEventDetail(9999L));

        assertEquals(ErrorCode.EVENT_NOT_FOUND, ex.getErrorCode());
        verifyNoInteractions(redissonClient, eventMapper);
    }

    @Test
    void cacheMissLoadsDbUnderMutexAndPopulatesRedisAndLocal() throws Exception {
        when(stringRedisTemplate.opsForValue()).thenReturn(valueOperations);
        when(valueOperations.get(RedisKeyBuilder.eventDetailKey(1001L))).thenReturn(null);
        when(redissonClient.getLock(RedisKeyBuilder.eventLockKey(1001L))).thenReturn(rLock);
        when(rLock.tryLock(3L, 10L, TimeUnit.SECONDS)).thenReturn(true);
        when(rLock.isHeldByCurrentThread()).thenReturn(true);

        EventEntity event = EventEntity.builder()
                .eventId(1001L).title("星海演唱会").venue("梅奔").city("上海")
                .showTime(LocalDateTime.now().plusDays(10)).perUserLimit(2).status(2).build();
        TicketTierEntity tier = TicketTierEntity.builder()
                .tierId(2001L).eventId(1001L).tierName("看台380").priceFen(38000L).totalStock(1600).bucketCount(16).build();
        when(eventMapper.selectByEventId(1001L)).thenReturn(event);
        when(ticketTierMapper.selectByEventId(1001L)).thenReturn(List.of(tier));

        EventDetailResponse result = service.getEventDetail(1001L);

        assertEquals(1001L, result.getEventId());
        assertEquals(1, result.getTiers().size());
        assertNotNull(localCache.getIfPresent(1001L));

        ArgumentCaptor<Duration> ttlCaptor = ArgumentCaptor.forClass(Duration.class);
        verify(valueOperations).set(eq(RedisKeyBuilder.eventDetailKey(1001L)), anyString(), ttlCaptor.capture());
        long ttl = ttlCaptor.getValue().getSeconds();
        assertTrue(ttl >= 600L && ttl <= 720L, "TTL should be 600s + [0..120]s jitter");
        verify(rLock).unlock();
    }

    @Test
    void nonExistentEventWritesNullSentinelWith60sTtl() throws Exception {
        when(stringRedisTemplate.opsForValue()).thenReturn(valueOperations);
        when(valueOperations.get(RedisKeyBuilder.eventDetailKey(4040L))).thenReturn(null);
        when(redissonClient.getLock(RedisKeyBuilder.eventLockKey(4040L))).thenReturn(rLock);
        when(rLock.tryLock(3L, 10L, TimeUnit.SECONDS)).thenReturn(true);
        when(rLock.isHeldByCurrentThread()).thenReturn(true);
        when(eventMapper.selectByEventId(4040L)).thenReturn(null);

        BizException ex = assertThrows(BizException.class, () -> service.getEventDetail(4040L));
        assertEquals(ErrorCode.EVENT_NOT_FOUND, ex.getErrorCode());

        verify(valueOperations).set(
                RedisKeyBuilder.eventDetailKey(4040L),
                EventCacheService.NULL_SENTINEL,
                Duration.ofSeconds(60));
    }

    @Test
    void updateEventEnqueuesCacheInvalidateOutboxAndEvictsLocal() {
        EventEntity existing = EventEntity.builder().eventId(1001L).title("旧标题").status(2).build();
        when(eventMapper.selectByEventId(1001L)).thenReturn(existing);
        when(ticketTierMapper.selectByEventId(1001L)).thenReturn(List.of());
        localCache.put(1001L, EventDetailResponse.builder().eventId(1001L).title("旧标题").build());

        EventUpdateRequest req = new EventUpdateRequest();
        req.setTitle("新标题");
        EventDetailResponse updated = service.updateEvent(1001L, req);

        assertEquals("新标题", updated.getTitle());
        ArgumentCaptor<OutboxMessageEntity> outboxCaptor = ArgumentCaptor.forClass(OutboxMessageEntity.class);
        verify(outboxMessageMapper).insert(outboxCaptor.capture());
        assertEquals(MqTopicConstants.TOPIC_CACHE_INVALIDATE, outboxCaptor.getValue().getTopic());

        // Broadcast eviction clears Caffeine local cache
        service.evictLocalCache(1001L);
        assertNull(localCache.getIfPresent(1001L));
    }
}
