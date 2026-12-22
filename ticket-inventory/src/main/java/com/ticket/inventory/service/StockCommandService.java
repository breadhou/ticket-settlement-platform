package com.ticket.inventory.service;

import com.ticket.common.core.enums.StockOpType;
import com.ticket.common.mq.constants.MqTopicConstants;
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
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;

/**
 * Idempotent DB stock bucket command handlers for the three core MQ consumers (AC-3.4, BUG-07).
 * Protected by both t_mq_consume_log (uk_group_idem) and t_stock_log (uk_order_op).
 *
 * BUG-07 race safety:
 * - On FREEZE, if original bucket != 0 returns affected=0 while stock:mode:{tierId} == MERGED,
 *   fall back to freezing bucket 0 and persist the ACTUAL frozen bucket_no in t_stock_log(FREEZE).
 * - On ROLLBACK and CONFIRM, look up t_stock_log(FREEZE).bucket_no first so DB frozen_stock is
 *   always released/confirmed on the exact bucket that was actually locked.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class StockCommandService {

    private final TicketStockBucketMapper bucketMapper;
    private final StockLogMapper stockLogMapper;
    private final MqConsumeLogMapper consumeLogMapper;
    private final TicketRedisLuaExecutor luaExecutor;
    private final StringRedisTemplate stringRedisTemplate;

    @Transactional(rollbackFor = Exception.class)
    public boolean handleStockDeduct(StockDeductDbEvent event, String msgId) {
        validateStockOp(event == null ? null : event.getOrderNo(),
                event == null ? null : event.getTierId(),
                event == null ? null : event.getBucketNo(),
                event == null ? null : event.getTicketCount());

        String idempotentKey = "STOCK_DEDUCT:" + event.getOrderNo();
        if (!tryRecordConsumeLog(MqTopicConstants.CG_INVENTORY_STOCK_DEDUCT, idempotentKey, msgId)) {
            log.info("Idempotent skip STOCK_DEDUCT for orderNo={}", event.getOrderNo());
            return false;
        }
        if (stockLogMapper.findBucketNoByOrderNoAndOpType(event.getOrderNo(), StockOpType.FREEZE.getCode()) != null) {
            log.info("Idempotent skip FREEZE: t_stock_log already exists for orderNo={}", event.getOrderNo());
            return false;
        }

        int actualBucketNo = event.getBucketNo();
        int affected = bucketMapper.freezeStock(event.getTierId(), actualBucketNo, event.getTicketCount());
        if (affected == 0 && actualBucketNo != 0 && isTierMerged(event.getTierId())) {
            log.warn("Original bucket {} depleted after tail merge; falling back FREEZE to bucket 0 for orderNo={}, tierId={}",
                    actualBucketNo, event.getOrderNo(), event.getTierId());
            affected = bucketMapper.freezeStock(event.getTierId(), 0, event.getTicketCount());
            if (affected == 1) {
                actualBucketNo = 0;
            }
        }
        if (affected != 1) {
            throw new IllegalStateException(String.format(
                    "Failed to freeze stock in DB: orderNo=%s, tierId=%d, bucketNo=%d, count=%d, affected=%d",
                    event.getOrderNo(), event.getTierId(), event.getBucketNo(), event.getTicketCount(), affected));
        }

        // Do NOT swallow DuplicateKeyException here: rolling back the transaction prevents committing a duplicate freezeStock.
        stockLogMapper.insert(StockLogEntity.builder()
                .orderNo(event.getOrderNo())
                .tierId(event.getTierId())
                .bucketNo(actualBucketNo)
                .opType(StockOpType.FREEZE.getCode())
                .changeCount(event.getTicketCount())
                .createdAt(LocalDateTime.now())
                .build());

        log.info("Stock FREEZE committed: orderNo={}, tierId={}, reqBucket={}, actualBucket={}, count={}",
                event.getOrderNo(), event.getTierId(), event.getBucketNo(), actualBucketNo, event.getTicketCount());
        return true;
    }

    @Transactional(rollbackFor = Exception.class)
    public boolean handleOrderClosed(OrderClosedEvent event, String msgId) {
        validateStockOp(event == null ? null : event.getOrderNo(),
                event == null ? null : event.getTierId(),
                event == null ? null : event.getBucketNo(),
                event == null ? null : event.getTicketCount());

        String idempotentKey = "ORDER_CLOSED:" + event.getOrderNo();
        if (!tryRecordConsumeLog(MqTopicConstants.CG_INVENTORY_ORDER_CLOSED, idempotentKey, msgId)) {
            log.info("Idempotent skip ORDER_CLOSED for orderNo={}", event.getOrderNo());
            return false;
        }

        int dbBucketNo = resolveFreezeBucketNo(event.getOrderNo(), event.getBucketNo());
        if (!tryRecordStockLog(event.getOrderNo(), event.getTierId(), dbBucketNo,
                StockOpType.ROLLBACK, event.getTicketCount())) {
            log.info("Idempotent skip t_stock_log(ROLLBACK) for orderNo={}", event.getOrderNo());
            return false;
        }

        int affected = bucketMapper.rollbackStock(event.getTierId(), dbBucketNo, event.getTicketCount());
        if (affected != 1) {
            throw new IllegalStateException(String.format(
                    "Failed to rollback stock in DB: orderNo=%s, tierId=%d, dbBucketNo=%d, count=%d, affected=%d",
                    event.getOrderNo(), event.getTierId(), dbBucketNo, event.getTicketCount(), affected));
        }

        // After DB commit, restore Redis reservation on the original event bucketNo and release user limit.
        // If the tier is already MERGED and event.getBucketNo() != 0, TailMergeService sweeps the residual back to 0.
        TransactionAfterCommitSupport.runAfterCommit(() -> {
            boolean rolledBack = luaExecutor.rollbackBucketStock(
                    event.getTierId(), event.getBucketNo(), event.getOrderNo());
            boolean limitReleased = false;
            if (event.getEventId() != null && event.getUserId() != null
                    && event.getIdempotencyKey() != null && !event.getIdempotencyKey().isBlank()) {
                limitReleased = luaExecutor.releaseUserLimit(
                        event.getEventId(), event.getUserId(), event.getIdempotencyKey());
            }
            log.info("Redis post-commit rollback completed: orderNo={}, tierId={}, reqBucket={}, dbBucket={}, " +
                            "bucketRolledBack={}, limitReleased={}",
                    event.getOrderNo(), event.getTierId(), event.getBucketNo(), dbBucketNo, rolledBack, limitReleased);
        });

        log.info("Stock ROLLBACK committed: orderNo={}, tierId={}, dbBucket={}, count={}",
                event.getOrderNo(), event.getTierId(), dbBucketNo, event.getTicketCount());
        return true;
    }

    @Transactional(rollbackFor = Exception.class)
    public boolean handleOrderIssued(OrderIssuedEvent event, String msgId) {
        validateStockOp(event == null ? null : event.getOrderNo(),
                event == null ? null : event.getTierId(),
                event == null ? null : event.getBucketNo(),
                event == null ? null : event.getTicketCount());

        String idempotentKey = "ORDER_ISSUED:" + event.getOrderNo();
        if (!tryRecordConsumeLog(MqTopicConstants.CG_INVENTORY_ORDER_ISSUED, idempotentKey, msgId)) {
            log.info("Idempotent skip ORDER_ISSUED for orderNo={}", event.getOrderNo());
            return false;
        }

        int dbBucketNo = resolveFreezeBucketNo(event.getOrderNo(), event.getBucketNo());
        if (!tryRecordStockLog(event.getOrderNo(), event.getTierId(), dbBucketNo,
                StockOpType.CONFIRM, event.getTicketCount())) {
            log.info("Idempotent skip t_stock_log(CONFIRM) for orderNo={}", event.getOrderNo());
            return false;
        }

        int affected = bucketMapper.confirmStock(event.getTierId(), dbBucketNo, event.getTicketCount());
        if (affected != 1) {
            throw new IllegalStateException(String.format(
                    "Failed to confirm stock in DB: orderNo=%s, tierId=%d, dbBucketNo=%d, count=%d, affected=%d",
                    event.getOrderNo(), event.getTierId(), dbBucketNo, event.getTicketCount(), affected));
        }
        log.info("Stock CONFIRM committed: orderNo={}, tierId={}, dbBucket={}, count={}",
                event.getOrderNo(), event.getTierId(), dbBucketNo, event.getTicketCount());
        return true;
    }

    private int resolveFreezeBucketNo(String orderNo, int fallbackBucketNo) {
        Integer frozenBucket = stockLogMapper.findBucketNoByOrderNoAndOpType(orderNo, StockOpType.FREEZE.getCode());
        return (frozenBucket != null && frozenBucket >= 0) ? frozenBucket : fallbackBucketNo;
    }

    private boolean isTierMerged(long tierId) {
        String mode = stringRedisTemplate.opsForValue().get(RedisKeyBuilder.tierBucketModeKey(tierId));
        return StockWarmupAndQueryService.BUCKET_MODE_MERGED.equals(mode);
    }

    private boolean tryRecordConsumeLog(String consumerGroup, String idempotentKey, String msgId) {
        try {
            consumeLogMapper.insert(MqConsumeLogEntity.builder()
                    .consumerGroup(consumerGroup)
                    .idempotentKey(idempotentKey)
                    .msgId(msgId == null ? "" : msgId)
                    .consumeStatus(1)
                    .createdAt(LocalDateTime.now())
                    .build());
            return true;
        } catch (DuplicateKeyException ex) {
            return false;
        }
    }

    private boolean tryRecordStockLog(String orderNo, Long tierId, Integer bucketNo, StockOpType opType, Integer count) {
        try {
            stockLogMapper.insert(StockLogEntity.builder()
                    .orderNo(orderNo)
                    .tierId(tierId)
                    .bucketNo(bucketNo)
                    .opType(opType.getCode())
                    .changeCount(count)
                    .createdAt(LocalDateTime.now())
                    .build());
            return true;
        } catch (DuplicateKeyException ex) {
            return false;
        }
    }

    private void validateStockOp(String orderNo, Long tierId, Integer bucketNo, Integer ticketCount) {
        if (orderNo == null || orderNo.isBlank()
                || tierId == null || tierId <= 0
                || bucketNo == null || bucketNo < 0
                || ticketCount == null || ticketCount <= 0) {
            throw new IllegalArgumentException("Invalid stock operation event payload");
        }
    }
}
