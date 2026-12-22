package com.ticket.payment.service;

import com.ticket.common.core.enums.PaymentStatus;
import com.ticket.common.core.enums.RefundReason;
import com.ticket.common.core.enums.RefundStatus;
import com.ticket.common.core.exception.BizException;
import com.ticket.common.core.exception.ErrorCode;
import com.ticket.common.core.id.SnowflakeIdGenerator;
import com.ticket.common.core.money.MoneyUtils;
import com.ticket.common.mq.constants.MqTopicConstants;
import com.ticket.common.mq.event.AutoRefundEvent;
import com.ticket.common.mq.event.RefundSuccessEvent;
import com.ticket.common.mq.trace.TraceIdMqHelper;
import com.ticket.payment.entity.MockChannelBillEntity;
import com.ticket.payment.entity.MqConsumeLogEntity;
import com.ticket.payment.entity.PaymentOrderEntity;
import com.ticket.payment.entity.RefundOrderEntity;
import com.ticket.payment.mapper.MockChannelBillMapper;
import com.ticket.payment.mapper.MqConsumeLogMapper;
import com.ticket.payment.mapper.PaymentOrderMapper;
import com.ticket.payment.mapper.RefundOrderMapper;
import com.ticket.payment.metrics.PaymentMetrics;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;

/**
 * Idempotent original-route refund orchestration service (AC-5.4).
 * Shared by:
 * 1) TOPIC_AUTO_REFUND MQ consumer (late pay conflict / user refund),
 * 2) PAY_CLOSED unilateral reversal in PaymentCallbackService,
 * 3) RECONCILE_FIX in ReconcileService.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class RefundService {

    private final PaymentOrderMapper paymentOrderMapper;
    private final RefundOrderMapper refundOrderMapper;
    private final MockChannelBillMapper mockChannelBillMapper;
    private final MqConsumeLogMapper mqConsumeLogMapper;
    private final DoubleEntryLedgerService doubleEntryLedgerService;
    private final OutboxService outboxService;
    private final SnowflakeIdGenerator snowflakeIdGenerator;
    private final PaymentMetrics paymentMetrics;

    /**
     * Handles TOPIC_AUTO_REFUND with t_mq_consume_log idempotency protection.
     */
    @Transactional(rollbackFor = Exception.class)
    public void handleAutoRefundEvent(AutoRefundEvent event, String brokerMsgId) {
        if (event == null || !StringUtils.hasText(event.getOrderNo())) {
            log.warn("Ignoring invalid AutoRefundEvent: {}", event);
            return;
        }
        String idempotentKey = "AUTO_REFUND:" + event.getOrderNo();
        if (!tryRecordConsumeLog(MqTopicConstants.CG_PAYMENT_AUTO_REFUND, idempotentKey, brokerMsgId)) {
            log.info("Duplicate TOPIC_AUTO_REFUND ignored idempotently: orderNo={}", event.getOrderNo());
            return;
        }

        PaymentOrderEntity paymentOrder = StringUtils.hasText(event.getPayNo())
                ? paymentOrderMapper.selectByPayNo(event.getPayNo())
                : paymentOrderMapper.selectByOrderNo(event.getOrderNo());
        if (paymentOrder == null && StringUtils.hasText(event.getPayNo())) {
            paymentOrder = paymentOrderMapper.selectByOrderNo(event.getOrderNo());
        }
        if (paymentOrder == null) {
            log.warn("No payment order found for AutoRefundEvent: orderNo={}, payNo={}",
                    event.getOrderNo(), event.getPayNo());
            return;
        }

        RefundReason reason = resolveRefundReason(event.getRefundReason());
        processRefundForPayment(paymentOrder, reason, event.getRefundAmountFen());
    }

    /**
     * Full transactional refund flow starting from PAY_SUCCESS(20) / PAY_CLOSED(30) / PAY_REFUNDING(40).
     */
    @Transactional(rollbackFor = Exception.class)
    public RefundOrderEntity processRefundForPayment(
            PaymentOrderEntity paymentOrder,
            RefundReason reason,
            Long requestedAmountFen) {
        PaymentStatus currentStatus = PaymentStatus.fromCode(paymentOrder.getStatus());

        if (currentStatus == PaymentStatus.PAY_REFUNDED) {
            RefundOrderEntity existing = refundOrderMapper.selectByOrderNo(paymentOrder.getOrderNo());
            log.info("Payment already PAY_REFUNDED, returning existing refund idempotently: payNo={}, orderNo={}",
                    paymentOrder.getPayNo(), paymentOrder.getOrderNo());
            return existing;
        }

        if (currentStatus == PaymentStatus.PAY_SUCCESS) {
            currentStatus.assertCanTransitionTo(PaymentStatus.PAY_REFUNDING);
            int updated = paymentOrderMapper.casUpdateStatus(
                    paymentOrder.getPayNo(),
                    PaymentStatus.PAY_SUCCESS.getCode(),
                    PaymentStatus.PAY_REFUNDING.getCode());
            if (updated == 0) {
                PaymentOrderEntity latest = paymentOrderMapper.selectByPayNo(paymentOrder.getPayNo());
                if (latest != null && latest.getStatus() == PaymentStatus.PAY_REFUNDED.getCode()) {
                    return refundOrderMapper.selectByOrderNo(paymentOrder.getOrderNo());
                }
                if (latest == null || latest.getStatus() != PaymentStatus.PAY_REFUNDING.getCode()) {
                    throw new BizException(ErrorCode.PAYMENT_STATUS_ILLEGAL,
                            "支付单状态并发变更，无法推进退款: payNo=" + paymentOrder.getPayNo());
                }
            }
        } else if (currentStatus == PaymentStatus.PAY_CLOSED) {
            currentStatus.assertCanTransitionTo(PaymentStatus.PAY_REFUNDING);
            int updated = paymentOrderMapper.casUpdateStatus(
                    paymentOrder.getPayNo(),
                    PaymentStatus.PAY_CLOSED.getCode(),
                    PaymentStatus.PAY_REFUNDING.getCode());
            if (updated == 0) {
                PaymentOrderEntity latest = paymentOrderMapper.selectByPayNo(paymentOrder.getPayNo());
                if (latest != null && latest.getStatus() == PaymentStatus.PAY_REFUNDED.getCode()) {
                    return refundOrderMapper.selectByOrderNo(paymentOrder.getOrderNo());
                }
            }
        } else if (currentStatus != PaymentStatus.PAY_REFUNDING) {
            throw new BizException(ErrorCode.PAYMENT_STATUS_ILLEGAL,
                    "当前支付单状态不允许退款: payNo=" + paymentOrder.getPayNo() + ", status=" + currentStatus);
        }

        return executeRefundWithinTransaction(paymentOrder, reason, requestedAmountFen);
    }

    /**
     * Executes refund creation, mock channel refund bill insertion, reverse double-entry ledger,
     * payment order advancement to PAY_REFUNDED(50), and TOPIC_REFUND_SUCCESS Outbox write.
     * Caller MUST already be inside an active transaction and have paymentOrder in PAY_REFUNDING(40).
     */
    public RefundOrderEntity executeRefundWithinTransaction(
            PaymentOrderEntity paymentOrder,
            RefundReason reason,
            Long requestedAmountFen) {
        long refundAmountFen = (requestedAmountFen != null && requestedAmountFen > 0L)
                ? requestedAmountFen
                : paymentOrder.getAmountFen();
        MoneyUtils.assertPositive(refundAmountFen, "refundAmountFen");

        RefundReason effectiveReason = reason != null ? reason : RefundReason.LATE_PAY_CONFLICT;
        String orderNo = paymentOrder.getOrderNo();
        String payNo = paymentOrder.getPayNo();

        // 1. Idempotently create or fetch t_refund_order (protected by UNIQUE KEY uk_order_no)
        RefundOrderEntity refundOrder = getOrCreateRefundOrder(payNo, orderNo, refundAmountFen, effectiveReason);
        if (refundOrder.getStatus() == RefundStatus.SUCCESS.getCode()) {
            // Ensure payment order is also at terminal PAY_REFUNDED(50)
            paymentOrderMapper.casUpdateStatus(payNo, PaymentStatus.PAY_REFUNDING.getCode(), PaymentStatus.PAY_REFUNDED.getCode());
            log.info("Refund already SUCCESS, idempotent return: refundNo={}, orderNo={}", refundOrder.getRefundNo(), orderNo);
            return refundOrder;
        }

        // 2. CAS INIT(10) / FAILED(40) -> PROCESSING(20)
        RefundStatus refundStatus = RefundStatus.fromCode(refundOrder.getStatus());
        if (refundStatus == RefundStatus.INIT || refundStatus == RefundStatus.FAILED) {
            refundStatus.assertCanTransitionTo(RefundStatus.PROCESSING);
            int processingRows = refundOrderMapper.casUpdateStatus(
                    refundOrder.getRefundNo(),
                    refundStatus.getCode(),
                    RefundStatus.PROCESSING.getCode(),
                    null,
                    null);
            if (processingRows == 0) {
                RefundOrderEntity latestRefund = refundOrderMapper.selectByRefundNo(refundOrder.getRefundNo());
                if (latestRefund != null && latestRefund.getStatus() == RefundStatus.SUCCESS.getCode()) {
                    return latestRefund;
                }
            }
            refundOrder.setStatus(RefundStatus.PROCESSING.getCode());
        }

        // 3. Record simulated third-party channel REFUND bill
        String channelRefundNo = StringUtils.hasText(refundOrder.getChannelRefundNo())
                ? refundOrder.getChannelRefundNo()
                : snowflakeIdGenerator.nextIdWithPrefix("CHREF");
        LocalDateTime refundedAt = LocalDateTime.now();

        recordMockChannelRefundBill(channelRefundNo, refundOrder.getRefundNo(), refundAmountFen, refundedAt);

        // 4. Record reverse double-entry accounting entries (DEBIT PLATFORM_ESCROW / CREDIT CHANNEL_RECEIVABLE)
        doubleEntryLedgerService.recordRefundReversalEntries(refundOrder.getRefundNo(), orderNo, refundAmountFen);

        // 5. CAS refund PROCESSING(20) -> SUCCESS(30)
        RefundStatus.PROCESSING.assertCanTransitionTo(RefundStatus.SUCCESS);
        refundOrderMapper.casUpdateStatus(
                refundOrder.getRefundNo(),
                RefundStatus.PROCESSING.getCode(),
                RefundStatus.SUCCESS.getCode(),
                channelRefundNo,
                refundedAt);
        refundOrder.setStatus(RefundStatus.SUCCESS.getCode());
        refundOrder.setChannelRefundNo(channelRefundNo);
        refundOrder.setRefundedAt(refundedAt);

        // 6. CAS payment PAY_REFUNDING(40) -> PAY_REFUNDED(50)
        PaymentStatus.PAY_REFUNDING.assertCanTransitionTo(PaymentStatus.PAY_REFUNDED);
        paymentOrderMapper.casUpdateStatus(
                payNo,
                PaymentStatus.PAY_REFUNDING.getCode(),
                PaymentStatus.PAY_REFUNDED.getCode());

        // 7. Write TOPIC_REFUND_SUCCESS Outbox in the same transaction
        long refundedAtEpochMs = refundedAt.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();
        RefundSuccessEvent successEvent = RefundSuccessEvent.builder()
                .refundNo(refundOrder.getRefundNo())
                .payNo(payNo)
                .orderNo(orderNo)
                .userId(paymentOrder.getUserId())
                .refundAmountFen(refundAmountFen)
                .refundReason(effectiveReason.name())
                .channelRefundNo(channelRefundNo)
                .refundedAtEpochMs(refundedAtEpochMs)
                .traceId(TraceIdMqHelper.currentTraceIdOrGenerate())
                .build();

        outboxService.saveOutboxMessage(
                OutboxService.BIZ_TYPE_REFUND_SUCCESS,
                orderNo,
                MqTopicConstants.TOPIC_REFUND_SUCCESS,
                "",
                successEvent);

        if (effectiveReason == RefundReason.LATE_PAY_CONFLICT || effectiveReason == RefundReason.RECONCILE_FIX) {
            paymentMetrics.recordConflictRefund(effectiveReason.name());
        }

        log.info("Refund completed atomically: refundNo={}, payNo={}, orderNo={}, reason={}, amountFen={}",
                refundOrder.getRefundNo(), payNo, orderNo, effectiveReason, refundAmountFen);
        return refundOrder;
    }

    private RefundOrderEntity getOrCreateRefundOrder(
            String payNo, String orderNo, long refundAmountFen, RefundReason reason) {
        RefundOrderEntity existing = refundOrderMapper.selectByOrderNo(orderNo);
        if (existing != null) {
            return existing;
        }
        LocalDateTime now = LocalDateTime.now();
        RefundOrderEntity created = RefundOrderEntity.builder()
                .refundNo(snowflakeIdGenerator.nextIdWithPrefix("REF"))
                .payNo(payNo)
                .orderNo(orderNo)
                .refundAmountFen(refundAmountFen)
                .refundReason(reason.name())
                .status(RefundStatus.INIT.getCode())
                .createdAt(now)
                .updatedAt(now)
                .build();
        try {
            refundOrderMapper.insert(created);
            return created;
        } catch (DuplicateKeyException ex) {
            log.info("Concurrent refund creation hit uk_order_no, fetching existing refund: orderNo={}", orderNo);
            RefundOrderEntity concurrent = refundOrderMapper.selectByOrderNo(orderNo);
            if (concurrent == null) {
                throw new BizException(ErrorCode.REFUND_FAILED, "并发退款单创建冲突且回查失败: orderNo=" + orderNo, ex);
            }
            return concurrent;
        }
    }

    private void recordMockChannelRefundBill(
            String channelRefundNo, String refundNo, long refundAmountFen, LocalDateTime tradeTime) {
        if (mockChannelBillMapper.selectByChannelTradeNo(channelRefundNo) != null) {
            return;
        }
        MockChannelBillEntity refundBill = MockChannelBillEntity.builder()
                .channelTradeNo(channelRefundNo)
                .mchBizNo(refundNo)
                .billType(DoubleEntryLedgerService.BIZ_TYPE_REFUND)
                .amountFen(refundAmountFen)
                .billDate(LocalDate.now())
                .tradeTime(tradeTime)
                .build();
        try {
            mockChannelBillMapper.insert(refundBill);
        } catch (DuplicateKeyException ex) {
            log.info("Idempotent skip for existing refund channel bill: channelRefundNo={}", channelRefundNo);
        }
    }

    private boolean tryRecordConsumeLog(String consumerGroup, String idempotentKey, String brokerMsgId) {
        MqConsumeLogEntity logEntity = MqConsumeLogEntity.builder()
                .consumerGroup(consumerGroup)
                .idempotentKey(idempotentKey)
                .msgId(StringUtils.hasText(brokerMsgId) ? brokerMsgId : idempotentKey)
                .consumeStatus(1)
                .createdAt(LocalDateTime.now())
                .build();
        try {
            mqConsumeLogMapper.insert(logEntity);
            return true;
        } catch (DuplicateKeyException ex) {
            return false;
        }
    }

    private RefundReason resolveRefundReason(String raw) {
        if (!StringUtils.hasText(raw)) {
            return RefundReason.LATE_PAY_CONFLICT;
        }
        try {
            return RefundReason.valueOf(raw.trim().toUpperCase());
        } catch (IllegalArgumentException ex) {
            log.warn("Unrecognized refundReason '{}', defaulting to LATE_PAY_CONFLICT", raw);
            return RefundReason.LATE_PAY_CONFLICT;
        }
    }
}
