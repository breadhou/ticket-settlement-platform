package com.ticket.inventory.service;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.ticket.common.core.enums.EventStatus;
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
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class StockWarmupAndQueryServiceTest {

    @Mock
    private EventMapper eventMapper;
    @Mock
    private TicketTierMapper ticketTierMapper;
    @Mock
    private TicketStockBucketMapper bucketMapper;
    @Mock
    private StringRedisTemplate stringRedisTemplate;
    @Mock
    private ValueOperations<String, String> valueOperations;
    @Mock
    private TicketRedisLuaExecutor luaExecutor;
    @Mock
    private EventCacheService eventCacheService;

    private Cache<Long, StockSnapshotResponse> snapshotCache;
    private StockWarmupAndQueryService service;

    @BeforeEach
    void setUp() {
        snapshotCache = Caffeine.newBuilder().expireAfterWrite(Duration.ofSeconds(1)).maximumSize(100).build();
        service = new StockWarmupAndQueryService(
                eventMapper, ticketTierMapper, bucketMapper,
                stringRedisTemplate, luaExecutor, eventCacheService, snapshotCache, new InventoryProperties());
    }

    @Test
    void warmupSplitsStockEvenlyAndHandlesRemainderWithoutLoss() {
        EventEntity event = EventEntity.builder()
                .eventId(1001L).saleEndTime(LocalDateTime.now().plusDays(10)).status(1).build();
        TicketTierEntity evenTier = TicketTierEntity.builder()
                .tierId(2001L).eventId(1001L).totalStock(1600).bucketCount(16).build();
        TicketTierEntity oddTier = TicketTierEntity.builder()
                .tierId(2002L).eventId(1001L).totalStock(35).bucketCount(16).build();

        when(eventMapper.selectByEventId(1001L)).thenReturn(event);
        when(ticketTierMapper.selectByEventId(1001L)).thenReturn(List.of(evenTier, oddTier));
        when(stringRedisTemplate.opsForValue()).thenReturn(valueOperations);

        WarmupResponse resp = service.warmupEvent(1001L);

        assertEquals(2, resp.getWarmedTiers());
        assertEquals(32, resp.getTotalBuckets());
        assertEquals(1635, resp.getTotalWarmedStock());

        // Verify oddTier (35 / 16 = 2 remainder 3): buckets 0,1,2 get 3; buckets 3..15 get 2
        ArgumentCaptor<Integer> stockCaptor = ArgumentCaptor.forClass(Integer.class);
        verify(bucketMapper, times(16)).upsertBucket(eq(2002L), anyInt(), stockCaptor.capture(), anyInt());
        List<Integer> oddAllocations = stockCaptor.getAllValues();
        assertEquals(35, oddAllocations.stream().mapToInt(Integer::intValue).sum());
        assertEquals(3, oddAllocations.get(0));
        assertEquals(3, oddAllocations.get(2));
        assertEquals(2, oddAllocations.get(3));

        verify(valueOperations).set(eq(RedisKeyBuilder.tierBucketModeKey(2001L)), eq("MULTI"), any(Duration.class));
        verify(valueOperations).set(eq(RedisKeyBuilder.tierBucketModeKey(2002L)), eq("MULTI"), any(Duration.class));
        verify(eventMapper).updateStatusByEventId(1001L, EventStatus.ON_SALE.getCode());
    }

    @Test
    void stockSnapshotUsesClusterSafeSumWithoutMultiGet() {
        EventDetailResponse detail = EventDetailResponse.builder()
                .eventId(1001L)
                .tiers(List.of(
                        EventDetailResponse.TierDetailDTO.builder().tierId(2001L).tierName("看台380").totalStock(100).bucketCount(2).build(),
                        EventDetailResponse.TierDetailDTO.builder().tierId(2002L).tierName("内场1280").totalStock(100).bucketCount(2).build(),
                        EventDetailResponse.TierDetailDTO.builder().tierId(2003L).tierName("VIP").totalStock(100).bucketCount(2).build()
                ))
                .build();
        when(eventCacheService.getEventDetail(1001L)).thenReturn(detail);
        when(stringRedisTemplate.opsForValue()).thenReturn(valueOperations);
        when(valueOperations.get(RedisKeyBuilder.tierBucketModeKey(2001L))).thenReturn("MULTI");
        when(valueOperations.get(RedisKeyBuilder.tierBucketModeKey(2002L))).thenReturn("MULTI");
        when(valueOperations.get(RedisKeyBuilder.tierBucketModeKey(2003L))).thenReturn("MERGED");
        when(luaExecutor.sumBucketStocks(2001L, 2)).thenReturn(60);
        when(luaExecutor.sumBucketStocks(2002L, 2)).thenReturn(5);
        when(luaExecutor.sumBucketStocks(2003L, 2)).thenReturn(0);

        StockSnapshotResponse snapshot = service.getStockSnapshot(1001L);

        assertEquals(3, snapshot.getTiers().size());
        assertEquals("AVAILABLE", snapshot.getTiers().get(0).getStockStatus());
        assertEquals(60, snapshot.getTiers().get(0).getRemainingStock());
        assertEquals("TIGHT", snapshot.getTiers().get(1).getStockStatus());
        assertEquals(5, snapshot.getTiers().get(1).getRemainingStock());
        assertEquals("SOLD_OUT", snapshot.getTiers().get(2).getStockStatus());
        assertEquals(0, snapshot.getTiers().get(2).getRemainingStock());

        // BUG-06 guarantee: never call cross-slot multiGet
        verify(valueOperations, never()).multiGet(anyCollection());

        // Second call hits 1s Caffeine short cache
        StockSnapshotResponse second = service.getStockSnapshot(1001L);
        assertSame(snapshot, second);
        verify(luaExecutor, times(1)).sumBucketStocks(2001L, 2);
    }

    @Test
    void getTierTotalRemainingStockNeverCallsMultiGet() {
        TicketTierEntity tier = TicketTierEntity.builder()
                .tierId(2001L).eventId(1001L).totalStock(100).bucketCount(16).build();
        when(ticketTierMapper.selectByTierId(2001L)).thenReturn(tier);
        when(stringRedisTemplate.opsForValue()).thenReturn(valueOperations);
        when(valueOperations.get(RedisKeyBuilder.tierBucketModeKey(2001L))).thenReturn("MULTI");
        when(luaExecutor.sumBucketStocks(2001L, 16)).thenReturn(42);

        assertEquals(42, service.getTierTotalRemainingStock(2001L));
        verify(valueOperations, never()).multiGet(anyCollection());
    }
}
