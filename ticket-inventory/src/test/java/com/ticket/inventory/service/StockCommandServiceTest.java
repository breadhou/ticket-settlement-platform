package com.ticket.inventory.service;

import com.ticket.common.core.enums.StockOpType;
import com.ticket.common.mq.event.OrderClosedEvent;
import com.ticket.common.mq.event.OrderIssuedEvent;
import com.ticket.common.mq.event.StockDeductDbEvent;
import com.ticket.common.redis.key.RedisKeyBuilder;
import com.ticket.common.redis.lua.TicketRedisLuaExecutor;
import com.ticket.inventory.entity.MqConsumeLogEntity;
import com.ticket.inventory.entity.StockLogEntity;
import com.ticket.inventory.mapper.MqConsumeLogMapper;
import com.ticket.inventory.mapper.StockLogMapper;
import com.ticket.inventory.mapper.TicketStockBucketMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class StockCommandServiceTest {

    @Mock
    private TicketStockBucketMapper bucketMapper;
    @Mock
    private StockLogMapper stockLogMapper;
    @Mock
    private MqConsumeLogMapper consumeLogMapper;
    @Mock
    private TicketRedisLuaExecutor luaExecutor;
    @Mock
    private StringRedisTemplate stringRedisTemplate;
    @Mock
    private ValueOperations<String, String> valueOperations;

    private StockCommandService service;

    @BeforeEach
    void setUp() {
        service = new StockCommandService(bucketMapper, stockLogMapper, consumeLogMapper, luaExecutor, stringRedisTemplate);
    }

    @Test
    void freezeMessageDeliveredFiveTimesExecutesDbUpdateOnce() {
        StockDeductDbEvent event = StockDeductDbEvent.builder()
                .orderNo("ORD1001").tierId(2001L).bucketNo(3).ticketCount(2).build();

        when(consumeLogMapper.insert(any(MqConsumeLogEntity.class)))
                .thenReturn(1)
                .thenThrow(new DuplicateKeyException("uk_group_idem"));
        when(stockLogMapper.findBucketNoByOrderNoAndOpType("ORD1001", StockOpType.FREEZE.getCode())).thenReturn(null);
        when(stockLogMapper.insert(any(StockLogEntity.class))).thenReturn(1);
        when(bucketMapper.freezeStock(2001L, 3, 2)).thenReturn(1);

        assertTrue(service.handleStockDeduct(event, "MSG-1"));
        for (int i = 0; i < 4; i++) {
            assertFalse(service.handleStockDeduct(event, "MSG-1"));
        }

        verify(bucketMapper, times(1)).freezeStock(2001L, 3, 2);
        verify(stockLogMapper, times(1)).insert(any(StockLogEntity.class));
    }

    @Test
    void rollbackMessageDeliveredFiveTimesExecutesDbAndRedisOnce() {
        OrderClosedEvent event = OrderClosedEvent.builder()
                .orderNo("ORD1002").idempotencyKey("IDEM-1").userId(10001L)
                .eventId(1001L).tierId(2001L).bucketNo(5).ticketCount(1).build();

        when(consumeLogMapper.insert(any(MqConsumeLogEntity.class)))
                .thenReturn(1)
                .thenThrow(new DuplicateKeyException("uk_group_idem"));
        when(stockLogMapper.findBucketNoByOrderNoAndOpType("ORD1002", StockOpType.FREEZE.getCode())).thenReturn(5);
        when(stockLogMapper.insert(any(StockLogEntity.class))).thenReturn(1);
        when(bucketMapper.rollbackStock(2001L, 5, 1)).thenReturn(1);
        when(luaExecutor.rollbackBucketStock(2001L, 5, "ORD1002")).thenReturn(true);
        when(luaExecutor.releaseUserLimit(1001L, 10001L, "IDEM-1")).thenReturn(true);

        assertTrue(service.handleOrderClosed(event, "MSG-2"));
        for (int i = 0; i < 4; i++) {
            assertFalse(service.handleOrderClosed(event, "MSG-2"));
        }

        verify(bucketMapper, times(1)).rollbackStock(2001L, 5, 1);
        verify(luaExecutor, times(1)).rollbackBucketStock(2001L, 5, "ORD1002");
        verify(luaExecutor, times(1)).releaseUserLimit(1001L, 10001L, "IDEM-1");
    }

    @Test
    void confirmMessageDeliveredFiveTimesExecutesDbUpdateOnce() {
        OrderIssuedEvent event = OrderIssuedEvent.builder()
                .orderNo("ORD1003").userId(10001L).eventId(1001L).tierId(2001L)
                .bucketNo(7).ticketCount(2).ticketCodes(List.of("T1", "T2")).build();

        when(consumeLogMapper.insert(any(MqConsumeLogEntity.class)))
                .thenReturn(1)
                .thenThrow(new DuplicateKeyException("uk_group_idem"));
        when(stockLogMapper.findBucketNoByOrderNoAndOpType("ORD1003", StockOpType.FREEZE.getCode())).thenReturn(7);
        when(stockLogMapper.insert(any(StockLogEntity.class))).thenReturn(1);
        when(bucketMapper.confirmStock(2001L, 7, 2)).thenReturn(1);

        assertTrue(service.handleOrderIssued(event, "MSG-3"));
        for (int i = 0; i < 4; i++) {
            assertFalse(service.handleOrderIssued(event, "MSG-3"));
        }

        verify(bucketMapper, times(1)).confirmStock(2001L, 7, 2);
        verify(stockLogMapper, times(1)).insert(any(StockLogEntity.class));
    }

    @Test
    void bug07_inFlightFreezeFallsBackToBucketZeroWhenTierMergedAndSubsequentOpsFollowFreezeLog() {
        // 1. In-flight FREEZE arrives for bucket 3 AFTER tail merge drained bucket 3 into bucket 0
        StockDeductDbEvent freezeEvent = StockDeductDbEvent.builder()
                .orderNo("ORD-RACE-1").tierId(2001L).bucketNo(3).ticketCount(2).build();
        when(consumeLogMapper.insert(any(MqConsumeLogEntity.class))).thenReturn(1);
        when(stockLogMapper.findBucketNoByOrderNoAndOpType("ORD-RACE-1", StockOpType.FREEZE.getCode()))
                .thenReturn(null, 0);
        when(bucketMapper.freezeStock(2001L, 3, 2)).thenReturn(0);
        when(stringRedisTemplate.opsForValue()).thenReturn(valueOperations);
        when(valueOperations.get(RedisKeyBuilder.tierBucketModeKey(2001L))).thenReturn("MERGED");
        when(bucketMapper.freezeStock(2001L, 0, 2)).thenReturn(1);
        when(stockLogMapper.insert(any(StockLogEntity.class))).thenReturn(1);

        assertTrue(service.handleStockDeduct(freezeEvent, "MSG-F"));

        ArgumentCaptor<StockLogEntity> logCaptor = ArgumentCaptor.forClass(StockLogEntity.class);
        verify(stockLogMapper).insert(logCaptor.capture());
        assertEquals(0, logCaptor.getValue().getBucketNo(),
                "Actual frozen bucket_no (0) must be persisted in t_stock_log(FREEZE)");

        // 2. Subsequent ROLLBACK finds bucket 0 in t_stock_log(FREEZE), restores DB bucket 0,
        //    while Redis post-commit rollback still targets original reservation bucket 3
        OrderClosedEvent closeEvent = OrderClosedEvent.builder()
                .orderNo("ORD-RACE-1").idempotencyKey("IDEM-R").userId(10001L)
                .eventId(1001L).tierId(2001L).bucketNo(3).ticketCount(2).build();
        when(bucketMapper.rollbackStock(2001L, 0, 2)).thenReturn(1);
        when(luaExecutor.rollbackBucketStock(2001L, 3, "ORD-RACE-1")).thenReturn(true);

        assertTrue(service.handleOrderClosed(closeEvent, "MSG-C"));
        verify(bucketMapper).rollbackStock(2001L, 0, 2);
        verify(luaExecutor).rollbackBucketStock(2001L, 3, "ORD-RACE-1");

        // 3. CONFIRM also uses bucket 0 from t_stock_log(FREEZE)
        OrderIssuedEvent issuedEvent = OrderIssuedEvent.builder()
                .orderNo("ORD-RACE-1").userId(10001L).eventId(1001L)
                .tierId(2001L).bucketNo(3).ticketCount(2).build();
        when(bucketMapper.confirmStock(2001L, 0, 2)).thenReturn(1);

        assertTrue(service.handleOrderIssued(issuedEvent, "MSG-I"));
        verify(bucketMapper).confirmStock(2001L, 0, 2);
    }

    @Test
    void freezeSkipsWhenStockLogAlreadyExistsEvenIfConsumeLogCleared() {
        StockDeductDbEvent event = StockDeductDbEvent.builder()
                .orderNo("ORD-REPLAY-1").tierId(2001L).bucketNo(3).ticketCount(2).build();
        when(consumeLogMapper.insert(any(MqConsumeLogEntity.class))).thenReturn(1);
        when(stockLogMapper.findBucketNoByOrderNoAndOpType("ORD-REPLAY-1", StockOpType.FREEZE.getCode())).thenReturn(3);

        assertFalse(service.handleStockDeduct(event, "MSG-REPLAY"));
        verify(bucketMapper, never()).freezeStock(anyLong(), anyInt(), anyInt());
        verify(stockLogMapper, never()).insert(any(StockLogEntity.class));
    }

    @Test
    void freezePropagatesDuplicateKeyExceptionOnStockLogInsertToRollbackTx() {
        StockDeductDbEvent event = StockDeductDbEvent.builder()
                .orderNo("ORD-RACE-DUP").tierId(2001L).bucketNo(3).ticketCount(2).build();
        when(consumeLogMapper.insert(any(MqConsumeLogEntity.class))).thenReturn(1);
        when(stockLogMapper.findBucketNoByOrderNoAndOpType("ORD-RACE-DUP", StockOpType.FREEZE.getCode())).thenReturn(null);
        when(bucketMapper.freezeStock(2001L, 3, 2)).thenReturn(1);
        when(stockLogMapper.insert(any(StockLogEntity.class))).thenThrow(new DuplicateKeyException("uk_order_op"));

        assertThrows(DuplicateKeyException.class, () -> service.handleStockDeduct(event, "MSG-DUP"));
    }
}
