package com.ticket.common.redis;

import com.ticket.common.redis.key.RedisKeyBuilder;
import com.ticket.common.redis.lua.BucketDeductResult;
import com.ticket.common.redis.lua.LimitReserveResult;
import com.ticket.common.redis.lua.LuaScriptLoader;
import com.ticket.common.redis.lua.TicketRedisLuaExecutor;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class RedisKeyBuilderAndLuaTest {

    @Mock
    private StringRedisTemplate redisTemplate;

    @Mock
    private ValueOperations<String, String> valueOperations;

    @Test
    void shouldGenerateClusterHashTagKeysWithSameSlotGuarantee() {
        assertEquals("event:detail:{1001}", RedisKeyBuilder.eventDetailKey(1001L));
        assertEquals("lock:event:{1001}", RedisKeyBuilder.eventLockKey(1001L));
        assertEquals("limit:{1001_10001}", RedisKeyBuilder.limitKey(1001L, 10001L));
        assertEquals("grab:token:1001:10001", RedisKeyBuilder.grabTokenKey(1001L, 10001L));
        assertEquals("stock:mode:{2001}", RedisKeyBuilder.tierBucketModeKey(2001L));

        String stockKey = RedisKeyBuilder.stockKey(2001L, 7);
        String resvKey = RedisKeyBuilder.reservationKey(2001L, 7, "ORD123456");

        assertEquals("stock:{2001_7}", stockKey);
        assertEquals("resv:{2001_7}:ORD123456", resvKey);

        // Critical Redis Cluster multi-key Lua invariant: identical hash tags -> same hash slot
        assertEquals("2001_7", RedisKeyBuilder.extractHashTag(stockKey));
        assertEquals(
                RedisKeyBuilder.extractHashTag(stockKey),
                RedisKeyBuilder.extractHashTag(resvKey),
                "stockKey and reservationKey must share the exact same Redis Cluster Hash Tag"
        );

        assertThrows(IllegalArgumentException.class, () -> RedisKeyBuilder.reservationKey(2001L, 7, "  "));
    }

    @Test
    void shouldLoadAllFourLuaScriptsFromClasspath() {
        LuaScriptLoader loader = new LuaScriptLoader();

        assertNotNull(loader.getLimitReserveScript());
        assertNotNull(loader.getLimitReleaseScript());
        assertNotNull(loader.getBucketDeductScript());
        assertNotNull(loader.getBucketRollbackScript());

        assertTrue(loader.getLimitReserveScript().getScriptAsString().contains("HEXISTS"));
        assertTrue(loader.getLimitReleaseScript().getScriptAsString().contains("HDEL"));
        assertTrue(loader.getBucketDeductScript().getScriptAsString().contains("DECRBY"));
        assertTrue(loader.getBucketDeductScript().getScriptAsString().contains("RESERVED"));
        assertTrue(loader.getBucketRollbackScript().getScriptAsString().contains("RELEASED"));
        assertTrue(loader.getBucketRollbackScript().getScriptAsString().contains("INCRBY"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void shouldExecuteLuaScriptsAndDecodeResults() {
        LuaScriptLoader loader = new LuaScriptLoader();
        TicketRedisLuaExecutor executor = new TicketRedisLuaExecutor(redisTemplate, loader);

        when(redisTemplate.execute(eq(loader.getLimitReserveScript()), eq(List.of("limit:{1001_10001}")),
                eq("idem-1"), eq("2"), eq("2"), eq("86400"))).thenReturn(1L);
        assertEquals(LimitReserveResult.SUCCESS,
                executor.reserveUserLimit(1001L, 10001L, "idem-1", 2, 2, 86400L));

        when(redisTemplate.execute(eq(loader.getLimitReserveScript()), anyList(), any(), any(), any(), any()))
                .thenReturn(-2L);
        assertEquals(LimitReserveResult.LIMIT_EXCEEDED,
                executor.reserveUserLimit(1001L, 10001L, "idem-2", 1, 2, 86400L));

        when(redisTemplate.execute(eq(loader.getLimitReleaseScript()), eq(List.of("limit:{1001_10001}")),
                eq("idem-1"))).thenReturn(1L);
        assertTrue(executor.releaseUserLimit(1001L, 10001L, "idem-1"));

        when(redisTemplate.execute(eq(loader.getBucketDeductScript()),
                eq(List.of("stock:{2001_7}", "resv:{2001_7}:ORD99")),
                eq("2"), eq("10001"), eq("86400"))).thenReturn(1L);
        assertEquals(BucketDeductResult.SUCCESS,
                executor.deductBucketStock(2001L, 7, "ORD99", 2, 10001L, 86400L));

        when(redisTemplate.execute(eq(loader.getBucketRollbackScript()),
                eq(List.of("stock:{2001_7}", "resv:{2001_7}:ORD99")))).thenReturn(1L);
        assertTrue(executor.rollbackBucketStock(2001L, 7, "ORD99"));

        when(redisTemplate.hasKey("resv:{2001_7}:ORD99")).thenReturn(Boolean.TRUE);
        assertTrue(executor.hasReservation(2001L, 7, "ORD99"));

        verify(redisTemplate).execute(eq(loader.getLimitReserveScript()), eq(List.of("limit:{1001_10001}")),
                eq("idem-1"), eq("2"), eq("2"), eq("86400"));
        verify(redisTemplate).execute(eq(loader.getLimitReleaseScript()), eq(List.of("limit:{1001_10001}")),
                eq("idem-1"));
        verify(redisTemplate).execute(eq(loader.getBucketDeductScript()),
                eq(List.of("stock:{2001_7}", "resv:{2001_7}:ORD99")),
                eq("2"), eq("10001"), eq("86400"));
        verify(redisTemplate).execute(eq(loader.getBucketRollbackScript()),
                eq(List.of("stock:{2001_7}", "resv:{2001_7}:ORD99")));
        verify(redisTemplate).hasKey("resv:{2001_7}:ORD99");
    }

    @Test
    void shouldReadAndSumBucketStocksWithoutCrossSlotMultiGet() {
        TicketRedisLuaExecutor executor = new TicketRedisLuaExecutor(redisTemplate, new LuaScriptLoader());
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        when(valueOperations.get("stock:{2001_0}")).thenReturn("15");
        when(valueOperations.get("stock:{2001_1}")).thenReturn(null);
        when(valueOperations.get("stock:{2001_2}")).thenReturn("7");
        when(valueOperations.get("stock:{2001_3}")).thenReturn("-1");

        Map<Integer, Integer> stocks = executor.getBucketStocks(2001L, 4);
        assertEquals(4, stocks.size());
        assertEquals(15, stocks.get(0));
        assertEquals(0, stocks.get(1));
        assertEquals(7, stocks.get(2));
        assertEquals(0, stocks.get(3));

        assertEquals(22, executor.sumBucketStocks(2001L, 4));
        assertTrue(executor.getBucketStocks(2001L, 0).isEmpty());

        verify(valueOperations, never()).multiGet(anyCollection());
    }
}
