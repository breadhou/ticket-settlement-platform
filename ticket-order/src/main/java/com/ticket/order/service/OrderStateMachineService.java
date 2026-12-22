package com.ticket.order.service;

import com.ticket.common.api.dto.OrderSnapshotDTO;
import com.ticket.common.core.enums.OrderItemStatus;
import com.ticket.common.core.enums.OrderStatus;
import com.ticket.common.core.enums.RefundReason;
import com.ticket.common.core.exception.BizException;
import com.ticket.common.core.exception.ErrorCode;
import com.ticket.common.core.id.SnowflakeIdGenerator;
import com.ticket.common.mq.constants.MqTopicConstants;
import com.ticket.common.mq.event.AutoRefundEvent;
import com.ticket.common.mq.event.OrderClosedEvent;
import com.ticket.common.mq.event.OrderCreateTxEvent;
import com.ticket.common.mq.event.OrderIssuedEvent;
import com.ticket.common.mq.event.PaymentSuccessEvent;
import com.ticket.common.mq.event.RefundSuccessEvent;
import com.ticket.common.mq.event.StockDeductDbEvent;
import com.ticket.common.mq.trace.TraceIdMqHelper;
import com.ticket.order.config.OrderProperties;
import com.ticket.order.dto.OrderDetailResponse;
import com.ticket.order.entity.MqConsumeLogEntity;
import com.ticket.order.entity.OrderEntity;
import com.ticket.order.entity.OrderItemEntity;
import com.ticket.order.mapper.MqConsumeLogMapper;
import com.ticket.order.mapper.OrderItemMapper;
import com.ticket.order.mapper.OrderMapper;
import com.ticket.order.metrics.OrderMetrics;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Transactional order state machine service enforcing frozen CAS transitions and Outbox atomicity
 * (specs/01-domain-state-machines.md, AC-4.3, AC-4.4, AC-4.5).
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class OrderStateMachineService {

    public static final String CLOSE_REASON_TIMEOUT = "TIMEOUT_CLOSE";
    public static final String CLOSE_REASON_USER_CANCEL = "USER_CANCEL";

    private static final ZoneId SHANGHAI_ZONE = ZoneId.of("Asia/Shanghai");

    private final OrderMapper orderMapper;
    private final OrderItemMapper orderItemMapper;
    private final MqConsumeLogMapper mqConsumeLogMapper;
    private final OrderOutboxService orderOutboxService;
    private final HitBucketStore hitBucketStore;
    private final SnowflakeIdGenerator snowflakeIdGenerator;
    private final OrderProperties orderProperties;
    private final OrderMetrics orderMetrics;

    /**
     * AC-4.3: Idempotently creates t_order(UNPAID), t_order_item(PENDING_ISSUE),
     * t_outbox_message(TOPIC_STOCK_DEDUCT_DB), and t_mq_consume_log within a single DB transaction.
     *
     * @return the newly created OrderEntity, or null if idempotently skipped (already created).
     */
    @Transactional(rollbackFor = Exception.class)
    public OrderEntity createOrderFromTxEvent(OrderCreateTxEvent event, String msgId) {
        String orderNo = event.getOrderNo();
        if (!recordConsumeIdempotency(MqTopicConstants.CG_ORDER_CREATE, "ORDER_CREATE:" + orderNo, msgId)) {
            log.info("Idempotent skip for OrderCreateTxEvent: orderNo={}", orderNo);
            return null;
        }

        OrderEntity existing = orderMapper.selectByOrderNo(orderNo);
        if (existing != null) {
            log.info("Order already exists in DB, skipping duplicate creation: orderNo={}", orderNo);
            return null;
        }

        // Resolve true hitBucket persisted during executeLocalTransaction (handles cross-bucket borrowing)
        Integer storedHitBucket = hitBucketStore.getHitBucket(orderNo);
        int effectiveBucketNo = storedHitBucket != null
                ? storedHitBucket
                : (event.getBucketNo() != null ? event.getBucketNo() : 0);

        if (event.getIdempotencyKey() != null && !event.getIdempotencyKey().isBlank()) {
            hitBucketStore.saveIdempotencyKey(orderNo, event.getIdempotencyKey());
        }

        LocalDateTime now = LocalDateTime.now();
        LocalDateTime expireTime = now.plusMinutes(orderProperties.getOrderExpireMinutes());

        OrderEntity order = OrderEntity.builder()
                .orderNo(orderNo)
                .userId(event.getUserId())
                .eventId(event.getEventId())
                .tierId(event.getTierId())
                .bucketNo(effectiveBucketNo)
                .ticketCount(event.getTicketCount())
                .unitPriceFen(event.getUnitPriceFen())
                .totalAmountFen(event.getTotalAmountFen())
                .status(OrderStatus.UNPAID.getCode())
                .conflictFlag(0)
                .expireTime(expireTime)
                .version(0)
                .createdAt(now)
                .updatedAt(now)
                .build();
        orderMapper.insert(order);

        if (event.getHolders() != null) {
            for (OrderCreateTxEvent.OrderHolderSnapshot holder : event.getHolders()) {
                OrderItemEntity item = OrderItemEntity.builder()
                        .orderNo(orderNo)
                        .eventId(event.getEventId())
                        .holderId(holder.getHolderId())
                        .holderName(holder.getRealName())
                        .idCardHash(holder.getIdCardHash())
                        .itemStatus(OrderItemStatus.PENDING_ISSUE.getCode())
                        .createdAt(now)
                        .build();
                orderItemMapper.insert(item);
            }
        }

        String traceId = TraceIdMqHelper.currentTraceIdOrGenerate();
        StockDeductDbEvent stockDeductEvent = StockDeductDbEvent.builder()
                .orderNo(orderNo)
                .tierId(event.getTierId())
                .bucketNo(effectiveBucketNo)
                .ticketCount(event.getTicketCount())
                .traceId(traceId)
                .build();

        orderOutboxService.saveAndScheduleAsyncSend(
                "STOCK_DEDUCT_DB",
                orderNo,
                MqTopicConstants.TOPIC_STOCK_DEDUCT_DB,
                stockDeductEvent,
                traceId
        );

        log.info("Order created UNPAID: orderNo={}, userId={}, tierId={}, hitBucket={}, expireTime={}",
                orderNo, event.getUserId(), event.getTierId(), effectiveBucketNo, expireTime);
        return order;
    }

    /**
     * AC-4.4: Unified CAS order close / cancel entry point used by:
     * 1. OrderDelayCloseConsumer (TIMEOUT_CLOSE -> CLOSED 50)
     * 2. OrderTimeoutScanScheduler (TIMEOUT_CLOSE -> CLOSED 50)
     * 3. POST /api/v1/orders/{orderNo}/cancel (USER_CANCEL -> CANCELLED 40)
     */
    @Transactional(rollbackFor = Exception.class)
    public boolean closeOrCancelOrder(String orderNo, OrderStatus targetStatus, String closeReason, Long expectedUserId) {
        if (targetStatus != OrderStatus.CLOSED && targetStatus != OrderStatus.CANCELLED) {
            throw new IllegalArgumentException("targetStatus must be CLOSED or CANCELLED, got: " + targetStatus);
        }

        boolean isUserCancel = expectedUserId != null;
        OrderEntity order = orderMapper.selectByOrderNo(orderNo);
        if (order == null) {
            if (isUserCancel) {
                throw new BizException(ErrorCode.ORDER_NOT_FOUND);
            }
            log.warn("Skip {} because order does not exist: orderNo={}", closeReason, orderNo);
            return false;
        }

        if (isUserCancel && !Objects.equals(order.getUserId(), expectedUserId)) {
            throw new BizException(ErrorCode.FORBIDDEN, "无权操作他人订单");
        }

        OrderStatus currentStatus = OrderStatus.fromCode(order.getStatus());
        if (isUserCancel) {
            currentStatus.assertCanTransitionTo(targetStatus);
        } else if (!currentStatus.canTransitionTo(targetStatus)) {
            log.info("Order {} already in status {}({}), skip {}", orderNo, currentStatus.name(), currentStatus.getCode(), closeReason);
            return false;
        }

        int affected = orderMapper.casCloseOrCancel(orderNo, targetStatus.getCode(), LocalDateTime.now());
        if (affected == 0) {
            OrderEntity latest = orderMapper.selectByOrderNo(orderNo);
            if (isUserCancel) {
                throw new BizException(ErrorCode.ORDER_STATUS_ILLEGAL,
                        "订单状态已变化，无法取消: current=" + (latest == null ? "null" : latest.getStatus()));
            }
            log.info("CAS {} returned 0 for orderNo={}, latestStatus={}; idempotent skip",
                    closeReason, orderNo, latest == null ? null : latest.getStatus());
            return false;
        }

        String idempotencyKey = hitBucketStore.getIdempotencyKey(orderNo);
        if (idempotencyKey == null || idempotencyKey.isBlank()) {
            idempotencyKey = orderNo;
        }
        String traceId = TraceIdMqHelper.currentTraceIdOrGenerate();
        OrderClosedEvent closedEvent = OrderClosedEvent.builder()
                .orderNo(orderNo)
                .idempotencyKey(idempotencyKey)
                .userId(order.getUserId())
                .eventId(order.getEventId())
                .tierId(order.getTierId())
                .bucketNo(order.getBucketNo())
                .ticketCount(order.getTicketCount())
                .closeReason(closeReason)
                .traceId(traceId)
                .build();

        orderOutboxService.saveAndScheduleAsyncSend(
                "ORDER_CLOSED",
                orderNo,
                MqTopicConstants.TOPIC_ORDER_CLOSED,
                closedEvent,
                traceId
        );

        log.info("Order transitioned UNPAID(10) -> {}({}): orderNo={}, bucketNo={}, reason={}",
                targetStatus.name(), targetStatus.getCode(), orderNo, order.getBucketNo(), closeReason);
        return true;
    }

    /**
     * AC-4.5: Handles TOPIC_PAYMENT_SUCCESS with strict race-condition adjudication:
     * - If UNPAID(10): CAS 10 -> PAID(20) -> generate TCK- codes -> CAS 20 -> ISSUED(30) + TOPIC_ORDER_ISSUED outbox.
     * - If CLOSED(50) or CANCELLED(40): NEVER revive to PAID! CAS (40|50) -> REFUND_PENDING(60), conflict_flag=1,
     *   write TOPIC_AUTO_REFUND(LATE_PAY_CONFLICT) outbox, increment ticket_payment_conflict_refund_total.
     * - If already PAID/ISSUED/REFUND_PENDING/REFUNDED: idempotent ACK.
     */
    @Transactional(rollbackFor = Exception.class)
    public void handlePaymentSuccess(PaymentSuccessEvent event, String msgId) {
        String orderNo = event.getOrderNo();
        String idemSuffix = (event.getPayNo() != null && !event.getPayNo().isBlank()) ? event.getPayNo() : orderNo;
        if (!recordConsumeIdempotency(MqTopicConstants.CG_ORDER_PAYMENT_SUCCESS, "PAY_SUCCESS:" + idemSuffix, msgId)) {
            log.info("Idempotent skip for PaymentSuccessEvent: orderNo={}, payNo={}", orderNo, event.getPayNo());
            return;
        }

        OrderEntity order = orderMapper.selectByOrderNo(orderNo);
        if (order == null) {
            throw new IllegalStateException("Order not yet persisted for PaymentSuccessEvent, trigger MQ retry: orderNo=" + orderNo);
        }

        LocalDateTime paidTime = event.getPaidAtEpochMs() != null
                ? LocalDateTime.ofInstant(Instant.ofEpochMilli(event.getPaidAtEpochMs()), SHANGHAI_ZONE)
                : LocalDateTime.now();

        // Step 1: Attempt CAS UNPAID(10) -> PAID(20)
        int paidAffected = orderMapper.casMarkPaid(orderNo, paidTime);
        if (paidAffected == 1) {
            issueTicketsAndPublishOutbox(order);
            return;
        }

        // Step 2: CAS returned 0 -> re-query latest order to adjudicate idempotency vs late-pay conflict
        OrderEntity latest = orderMapper.selectByOrderNo(orderNo);
        OrderStatus latestStatus = OrderStatus.fromCode(latest.getStatus());

        if (latestStatus == OrderStatus.PAID
                || latestStatus == OrderStatus.ISSUED
                || latestStatus == OrderStatus.REFUND_PENDING
                || latestStatus == OrderStatus.REFUNDED) {
            log.info("PaymentSuccessEvent idempotently ignored for orderNo={} in status {}({})",
                    orderNo, latestStatus.name(), latestStatus.getCode());
            return;
        }

        if (latestStatus.isClosedOrCancelled()) {
            // RED-LINE INVARIANT: CLOSED(50) / CANCELLED(40) MUST NEVER transition to PAID(20) or ISSUED(30)
            latestStatus.assertCanTransitionTo(OrderStatus.REFUND_PENDING);
            int conflictAffected = orderMapper.casConflictToRefundPending(orderNo, paidTime);
            if (conflictAffected == 1) {
                long refundAmountFen = event.getAmountFen() != null ? event.getAmountFen() : latest.getTotalAmountFen();
                String traceId = TraceIdMqHelper.currentTraceIdOrGenerate();
                AutoRefundEvent autoRefundEvent = AutoRefundEvent.builder()
                        .orderNo(orderNo)
                        .payNo(event.getPayNo())
                        .userId(latest.getUserId())
                        .refundAmountFen(refundAmountFen)
                        .refundReason(RefundReason.LATE_PAY_CONFLICT.name())
                        .traceId(traceId)
                        .build();

                orderOutboxService.saveAndScheduleAsyncSend(
                        "AUTO_REFUND",
                        orderNo,
                        MqTopicConstants.TOPIC_AUTO_REFUND,
                        autoRefundEvent,
                        traceId
                );
                orderMetrics.incrementPaymentConflictRefund();

                log.warn("Late payment conflict detected! orderNo={}, prevStatus={}({}), transitioned to REFUND_PENDING(60) with conflict_flag=1 and emitted TOPIC_AUTO_REFUND",
                        orderNo, latestStatus.name(), latestStatus.getCode());
            } else {
                log.info("Concurrent conflict transition already handled for orderNo={}", orderNo);
            }
            return;
        }

        throw new BizException(ErrorCode.ORDER_STATUS_ILLEGAL,
                "Unexpected order status during PaymentSuccessEvent: " + latestStatus);
    }

    private void issueTicketsAndPublishOutbox(OrderEntity order) {
        OrderStatus.PAID.assertCanTransitionTo(OrderStatus.ISSUED);

        String orderNo = order.getOrderNo();
        List<OrderItemEntity> items = orderItemMapper.selectByOrderNo(orderNo);
        List<String> ticketCodes = new ArrayList<>();
        if (items != null) {
            for (OrderItemEntity item : items) {
                String ticketCode = generateTicketCode();
                orderItemMapper.updateTicketCodeAndStatus(item.getId(), ticketCode, OrderItemStatus.ISSUED.getCode());
                ticketCodes.add(ticketCode);
            }
        }

        int issuedAffected = orderMapper.casMarkIssued(orderNo);
        if (issuedAffected != 1) {
            throw new BizException(ErrorCode.CONFLICT, "CAS PAID(20) -> ISSUED(30) failed for orderNo=" + orderNo);
        }

        String traceId = TraceIdMqHelper.currentTraceIdOrGenerate();
        OrderIssuedEvent issuedEvent = OrderIssuedEvent.builder()
                .orderNo(orderNo)
                .userId(order.getUserId())
                .eventId(order.getEventId())
                .tierId(order.getTierId())
                .bucketNo(order.getBucketNo())
                .ticketCount(order.getTicketCount())
                .ticketCodes(ticketCodes)
                .traceId(traceId)
                .build();

        orderOutboxService.saveAndScheduleAsyncSend(
                "ORDER_ISSUED",
                orderNo,
                MqTopicConstants.TOPIC_ORDER_ISSUED,
                issuedEvent,
                traceId
        );

        log.info("Order paid and issued: orderNo={}, ticketCodes={}", orderNo, ticketCodes);
    }

    /**
     * AC-4.5 & Gate-1 closure: Handles TOPIC_REFUND_SUCCESS.
     * Supports CAS transition to terminal REFUNDED(70) from:
     * - REFUND_PENDING(60)
     * - CLOSED(50) / CANCELLED(40) (unilateral payment reversal / reconcile fix, also sets conflict_flag=1)
     * Voids all order items and NEVER touches inventory stock.
     */
    @Transactional(rollbackFor = Exception.class)
    public void handleRefundSuccess(RefundSuccessEvent event, String msgId) {
        String orderNo = event.getOrderNo();
        String idemSuffix = (event.getRefundNo() != null && !event.getRefundNo().isBlank()) ? event.getRefundNo() : orderNo;
        if (!recordConsumeIdempotency(MqTopicConstants.CG_ORDER_REFUND_SUCCESS, "REFUND_SUCCESS:" + idemSuffix, msgId)) {
            log.info("Idempotent skip for RefundSuccessEvent: orderNo={}, refundNo={}", orderNo, event.getRefundNo());
            return;
        }

        OrderEntity order = orderMapper.selectByOrderNo(orderNo);
        if (order == null) {
            log.warn("Order not found when handling RefundSuccessEvent: orderNo={}, refundNo={}", orderNo, event.getRefundNo());
            return;
        }

        OrderStatus currentStatus = OrderStatus.fromCode(order.getStatus());
        if (currentStatus == OrderStatus.REFUNDED) {
            log.info("Order already REFUNDED(70), idempotent ACK: orderNo={}", orderNo);
            return;
        }

        currentStatus.assertCanTransitionTo(OrderStatus.REFUNDED);

        int affected;
        if (currentStatus == OrderStatus.REFUND_PENDING) {
            affected = orderMapper.casMarkRefundedFromPending(orderNo);
        } else {
            // CLOSED(50) or CANCELLED(40) unilateral reversal / reconcile fix closure
            affected = orderMapper.casMarkRefundedFromClosedOrCancelled(orderNo);
        }

        if (affected == 0) {
            OrderEntity latest = orderMapper.selectByOrderNo(orderNo);
            OrderStatus latestStatus = latest != null ? OrderStatus.fromCode(latest.getStatus()) : null;
            if (latestStatus == OrderStatus.REFUNDED) {
                log.info("Order concurrently transitioned to REFUNDED(70), idempotent ACK: orderNo={}", orderNo);
                return;
            }
            if (latestStatus == OrderStatus.REFUND_PENDING) {
                affected = orderMapper.casMarkRefundedFromPending(orderNo);
            } else if (latestStatus != null && latestStatus.isClosedOrCancelled()) {
                affected = orderMapper.casMarkRefundedFromClosedOrCancelled(orderNo);
            }
        }

        if (affected == 1) {
            orderItemMapper.updateStatusByOrderNo(orderNo, OrderItemStatus.VOIDED.getCode());
            log.info("Order transitioned {}({}) -> REFUNDED(70) and items VOIDED: orderNo={}, refundNo={}, reason={}",
                    currentStatus.name(), currentStatus.getCode(), orderNo, event.getRefundNo(), event.getRefundReason());
        } else {
            log.warn("CAS to REFUNDED(70) affected 0 rows for orderNo={}, refundNo={}", orderNo, event.getRefundNo());
        }
    }

    public OrderDetailResponse getOrderDetail(String orderNo, Long requestUserId) {
        OrderEntity order = orderMapper.selectByOrderNo(orderNo);
        if (order == null) {
            throw new BizException(ErrorCode.ORDER_NOT_FOUND);
        }
        if (!Objects.equals(order.getUserId(), requestUserId)) {
            throw new BizException(ErrorCode.FORBIDDEN, "无权查看他人订单");
        }

        List<OrderItemEntity> items = orderItemMapper.selectByOrderNo(orderNo);
        List<OrderDetailResponse.OrderItemVO> itemVOs = new ArrayList<>();
        if (items != null) {
            for (OrderItemEntity item : items) {
                itemVOs.add(OrderDetailResponse.OrderItemVO.builder()
                        .holderId(item.getHolderId())
                        .holderName(item.getHolderName())
                        .ticketCode(item.getTicketCode())
                        .itemStatus(item.getItemStatus())
                        .build());
            }
        }

        OrderStatus statusEnum = OrderStatus.fromCode(order.getStatus());
        return OrderDetailResponse.builder()
                .orderNo(order.getOrderNo())
                .userId(order.getUserId())
                .eventId(order.getEventId())
                .tierId(order.getTierId())
                .bucketNo(order.getBucketNo())
                .ticketCount(order.getTicketCount())
                .unitPriceFen(order.getUnitPriceFen())
                .totalAmountFen(order.getTotalAmountFen())
                .status(order.getStatus())
                .statusDesc(statusEnum.getDesc())
                .conflictFlag(order.getConflictFlag())
                .expireTime(order.getExpireTime())
                .paidTime(order.getPaidTime())
                .closedTime(order.getClosedTime())
                .items(itemVOs)
                .build();
    }

    public OrderSnapshotDTO getOrderSnapshot(String orderNo) {
        OrderEntity order = orderMapper.selectByOrderNo(orderNo);
        if (order == null) {
            throw new BizException(ErrorCode.ORDER_NOT_FOUND);
        }
        return OrderSnapshotDTO.builder()
                .orderNo(order.getOrderNo())
                .userId(order.getUserId())
                .eventId(order.getEventId())
                .tierId(order.getTierId())
                .bucketNo(order.getBucketNo())
                .ticketCount(order.getTicketCount())
                .unitPriceFen(order.getUnitPriceFen())
                .totalAmountFen(order.getTotalAmountFen())
                .status(order.getStatus())
                .conflictFlag(order.getConflictFlag())
                .expireTime(order.getExpireTime())
                .build();
    }

    private boolean recordConsumeIdempotency(String consumerGroup, String idempotentKey, String msgId) {
        MqConsumeLogEntity consumeLog = MqConsumeLogEntity.builder()
                .consumerGroup(consumerGroup)
                .idempotentKey(idempotentKey)
                .msgId(msgId != null && !msgId.isBlank() ? msgId : idempotentKey)
                .consumeStatus(1)
                .createdAt(LocalDateTime.now())
                .build();
        try {
            mqConsumeLogMapper.insert(consumeLog);
            return true;
        } catch (DuplicateKeyException ex) {
            return false;
        }
    }

    private String generateTicketCode() {
        return "TCK-" + Long.toHexString(snowflakeIdGenerator.nextId()).toUpperCase();
    }
}
