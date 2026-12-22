package com.ticket.inventory.service;

import com.ticket.common.redis.key.RedisKeyBuilder;
import com.ticket.common.redis.lua.TicketRedisLuaExecutor;
import com.ticket.inventory.config.InventoryMetrics;
import com.ticket.inventory.config.InventoryProperties;
import com.ticket.inventory.entity.TicketTierEntity;
import com.ticket.inventory.mapper.TicketTierMapper;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.data.redis.core.script.RedisScript;

import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class TailMergeServiceTest {

    @Mock
    private TicketTierMapper ticketTierMapper;
    @Mock
    private TailMergeDbExecutor tailMergeDbExecutor;
    @Mock
    private StringRedisTemplate stringRedisTemplate;
    @Mock
    private ValueOperations<String, String> valueOperations;
    @Mock
    private TicketRedisLuaExecutor luaExecutor;
    @Mock
    private RedissonClient redissonClient;
    @Mock
    private RLock rLock;

    private InventoryMetrics metrics;
    private TailMergeService service;

    @BeforeEach
    void setUp() {
        metrics = new InventoryMetrics(new SimpleMeterRegistry());
        service = new TailMergeService(
                ticketTierMapper, tailMergeDbExecutor, stringRedisTemplate,
                luaExecutor, redissonClient, new InventoryProperties(), metrics);
    }

    @Test
    void mergesTailStockToBucketZeroWhenBelowThresholdWithoutMultiGet() throws Exception {
        TicketTierEntity tier = TicketTierEntity.builder()
                .tierId(2001L).totalStock(1600).bucketCount(4).build();

        when(stringRedisTemplate.opsForValue()).thenReturn(valueOperations);
        when(valueOperations.get(RedisKeyBuilder.tierBucketModeKey(2001L))).thenReturn("MULTI");
        // Threshold = max(32, 1600 * 5% = 80) = 80. Remaining = 14 <= 80
        when(luaExecutor.sumBucketStocks(2001L, 4)).thenReturn(14);
        when(redissonClient.getLock("lock:tail-merge:{2001}")).thenReturn(rLock);
        when(rLock.tryLock(0L, 10L, TimeUnit.SECONDS)).thenReturn(true);
        when(rLock.isHeldByCurrentThread()).thenReturn(true);

        when(stringRedisTemplate.execute(any(RedisScript.class), eq(List.of(RedisKeyBuilder.stockKey(2001L, 1))))).thenReturn(3L);
        when(stringRedisTemplate.execute(any(RedisScript.class), eq(List.of(RedisKeyBuilder.stockKey(2001L, 2))))).thenReturn(4L);
        when(stringRedisTemplate.execute(any(RedisScript.class), eq(List.of(RedisKeyBuilder.stockKey(2001L, 3))))).thenReturn(2L);
        when(tailMergeDbExecutor.mergeBucketsToZeroInDb(2001L)).thenReturn(9);

        boolean merged = service.tryMergeTier(tier);

        assertTrue(merged);
        verify(valueOperations, never()).multiGet(anyCollection());
        verify(valueOperations).increment(RedisKeyBuilder.stockKey(2001L, 0), 9L);
        verify(tailMergeDbExecutor).mergeBucketsToZeroInDb(2001L);
        verify(valueOperations).set(RedisKeyBuilder.tierBucketModeKey(2001L), "MERGED");
        assertEquals(1.0, metrics.getBucketBorrowCount());
        verify(rLock).unlock();
    }

    @Test
    void skipsMergeWhenRemainingStockExceedsThreshold() {
        TicketTierEntity tier = TicketTierEntity.builder()
                .tierId(2001L).totalStock(1600).bucketCount(4).build();

        when(stringRedisTemplate.opsForValue()).thenReturn(valueOperations);
        when(valueOperations.get(RedisKeyBuilder.tierBucketModeKey(2001L))).thenReturn("MULTI");
        when(luaExecutor.sumBucketStocks(2001L, 4)).thenReturn(200);

        assertFalse(service.tryMergeTier(tier));
        verifyNoInteractions(redissonClient, tailMergeDbExecutor);
        assertEquals(0.0, metrics.getBucketBorrowCount());
    }

    @Test
    void skipsSweepWhenAlreadyMergedAndNoNonZeroResiduals() {
        TicketTierEntity tier = TicketTierEntity.builder()
                .tierId(2001L).totalStock(1600).bucketCount(4).build();

        when(stringRedisTemplate.opsForValue()).thenReturn(valueOperations);
        when(valueOperations.get(RedisKeyBuilder.tierBucketModeKey(2001L))).thenReturn("MERGED");
        when(luaExecutor.getBucketStocks(2001L, 4)).thenReturn(Map.of(0, 12, 1, 0, 2, 0, 3, 0));

        assertFalse(service.tryMergeTier(tier));
        verifyNoInteractions(redissonClient, tailMergeDbExecutor);
    }

    @Test
    void bug07_sweepsDelayedRollbackResidualStockInMergedTierBackToZero() throws Exception {
        TicketTierEntity tier = TicketTierEntity.builder()
                .tierId(2001L).totalStock(1600).bucketCount(4).build();

        when(stringRedisTemplate.opsForValue()).thenReturn(valueOperations);
        when(valueOperations.get(RedisKeyBuilder.tierBucketModeKey(2001L))).thenReturn("MERGED");
        // Residual 2 tickets returned to bucket 3 after merge
        when(luaExecutor.getBucketStocks(2001L, 4)).thenReturn(Map.of(0, 5, 1, 0, 2, 0, 3, 2));
        when(redissonClient.getLock("lock:tail-merge:{2001}")).thenReturn(rLock);
        when(rLock.tryLock(0L, 10L, TimeUnit.SECONDS)).thenReturn(true);
        when(rLock.isHeldByCurrentThread()).thenReturn(true);
        when(stringRedisTemplate.execute(any(RedisScript.class), eq(List.of(RedisKeyBuilder.stockKey(2001L, 1))))).thenReturn(0L);
        when(stringRedisTemplate.execute(any(RedisScript.class), eq(List.of(RedisKeyBuilder.stockKey(2001L, 2))))).thenReturn(0L);
        when(stringRedisTemplate.execute(any(RedisScript.class), eq(List.of(RedisKeyBuilder.stockKey(2001L, 3))))).thenReturn(2L);
        when(tailMergeDbExecutor.mergeBucketsToZeroInDb(2001L)).thenReturn(0);

        assertTrue(service.tryMergeTier(tier));
        verify(valueOperations).increment(RedisKeyBuilder.stockKey(2001L, 0), 2L);
        verify(tailMergeDbExecutor).mergeBucketsToZeroInDb(2001L);
        assertEquals(1.0, metrics.getBucketBorrowCount());
        verify(rLock).unlock();
    }
}
