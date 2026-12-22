package com.ticket.payment.service;

import com.ticket.common.core.enums.PaymentStatus;
import com.ticket.common.core.enums.RefundReason;
import com.ticket.common.core.exception.BizException;
import com.ticket.common.core.exception.ErrorCode;
import com.ticket.common.mq.constants.MqTopicConstants;
import com.ticket.common.mq.event.PaymentSuccessEvent;
import com.ticket.common.mq.trace.TraceIdMqHelper;
import com.ticket.payment.config.PaymentProperties;
import com.ticket.payment.dto.PaymentCallbackRequest;
import com.ticket.payment.entity.PaymentOrderEntity;
import com.ticket.payment.mapper.PaymentOrderMapper;
import com.ticket.payment.util.HmacSignatureUtils;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Objects;

/**
 * Payment callback verification, SQL CAS arbitration, immutable double-entry ledger, and unilateral reversal.
 * Covers AC-5.3, AC-E2E.1 (10x concurrent duplicate callbacks), and AC-E2E.2 (late pay conflict auto-reversal).
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PaymentCallbackService {

    public static final String CALLBACK_ACK = "SUCCESS";

    private final PaymentProperties paymentProperties;
    private final PaymentOrderMapper paymentOrderMapper;
    private final DoubleEntryLedgerService doubleEntryLedgerService;
    private final OutboxService outboxService;
    private final RefundService refundService;

    /**
     * Handles third-party channel payment callback with strict HMAC-SHA256 verification,
     * amount validation, and SQL CAS state machine transitions.
     */
    @Transactional(rollbackFor = Exception.class)
    public String handleCallback(PaymentCallbackRequest request) {
        // 1. Strict HMAC-SHA256 signature verification
        boolean validSignature = HmacSignatureUtils.verify(
                request.getPayNo(),
                request.getOrderNo(),
                request.getChannelTradeNo(),
                request.getAmountFen(),
                request.getTimestamp(),
                request.getSignature(),
                paymentProperties.getMockChannelSecret());
        if (!validSignature) {
            log.warn("Payment callback signature invalid: payNo={}, channelTradeNo={}",
                    request.getPayNo(), request.getChannelTradeNo());
            throw new BizException(ErrorCode.PAYMENT_SIGN_INVALID);
        }

        // 2. Load payment order and validate orderNo & amountFen
        PaymentOrderEntity paymentOrder = paymentOrderMapper.selectByPayNo(request.getPayNo());
        if (paymentOrder == null) {
            throw new BizException(ErrorCode.PAYMENT_NOT_FOUND, "支付单不存在: " + request.getPayNo());
        }
        if (!Objects.equals(paymentOrder.getOrderNo(), request.getOrderNo())) {
            throw new BizException(ErrorCode.BAD_REQUEST,
                    "回调订单号与支付单不匹配: payNo=" + request.getPayNo());
        }
        if (!Objects.equals(paymentOrder.getAmountFen(), request.getAmountFen())) {
            log.warn("Payment callback amount mismatch: payNo={}, expectedFen={}, actualFen={}",
                    request.getPayNo(), paymentOrder.getAmountFen(), request.getAmountFen());
            throw new BizException(ErrorCode.PAYMENT_AMOUNT_MISMATCH,
                    String.format("回调金额不一致: expected=%d, actual=%d",
                            paymentOrder.getAmountFen(), request.getAmountFen()));
        }

        PaymentStatus currentStatus = PaymentStatus.fromCode(paymentOrder.getStatus());

        // 3. Path A: Normal PAY_INIT(10) -> PAY_SUCCESS(20)
        if (currentStatus == PaymentStatus.PAY_INIT) {
            currentStatus.assertCanTransitionTo(PaymentStatus.PAY_SUCCESS);
            LocalDateTime paidAt = LocalDateTime.now();
            int updated = paymentOrderMapper.casMarkPaid(
                    paymentOrder.getPayNo(),
                    PaymentStatus.PAY_INIT.getCode(),
                    PaymentStatus.PAY_SUCCESS.getCode(),
                    request.getChannelTradeNo(),
                    paidAt);

            if (updated == 1) {
                doubleEntryLedgerService.recordPaymentEntries(
                        paymentOrder.getPayNo(), paymentOrder.getOrderNo(), paymentOrder.getAmountFen());

                long paidAtEpochMs = paidAt.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();
                PaymentSuccessEvent successEvent = PaymentSuccessEvent.builder()
                        .payNo(paymentOrder.getPayNo())
                        .orderNo(paymentOrder.getOrderNo())
                        .userId(paymentOrder.getUserId())
                        .channelTradeNo(request.getChannelTradeNo())
                        .amountFen(paymentOrder.getAmountFen())
                        .paidAtEpochMs(paidAtEpochMs)
                        .traceId(TraceIdMqHelper.currentTraceIdOrGenerate())
                        .build();

                outboxService.saveOutboxMessage(
                        OutboxService.BIZ_TYPE_PAY_SUCCESS,
                        paymentOrder.getPayNo(),
                        MqTopicConstants.TOPIC_PAYMENT_SUCCESS,
                        "",
                        successEvent);

                log.info("Payment callback succeeded (PAY_INIT->PAY_SUCCESS): payNo={}, orderNo={}, channelTradeNo={}",
                        paymentOrder.getPayNo(), paymentOrder.getOrderNo(), request.getChannelTradeNo());
                return CALLBACK_ACK;
            }

            // Lost CAS race: reload latest state to distinguish duplicate callback vs concurrent ORDER_CLOSED
            PaymentOrderEntity latest = paymentOrderMapper.selectByPayNo(paymentOrder.getPayNo());
            if (latest == null) {
                throw new BizException(ErrorCode.PAYMENT_NOT_FOUND, "支付单不存在: " + request.getPayNo());
            }
            PaymentStatus latestStatus = PaymentStatus.fromCode(latest.getStatus());
            if (latestStatus == PaymentStatus.PAY_CLOSED) {
                return handleUnilateralLatePayOnClosed(latest, request.getChannelTradeNo());
            }
            // PAY_SUCCESS / PAY_REFUNDING / PAY_REFUNDED => idempotent duplicate callback
            log.info("Duplicate callback lost CAS race, idempotent ACK: payNo={}, latestStatus={}",
                    paymentOrder.getPayNo(), latestStatus);
            return CALLBACK_ACK;
        }

        // 4. Path B: Unilateral late payment on PAY_CLOSED(30) -> PAY_REFUNDING(40) -> PAY_REFUNDED(50)
        // CRITICAL INVARIANT: PAY_CLOSED MUST NEVER transition to PAY_SUCCESS!
        if (currentStatus == PaymentStatus.PAY_CLOSED) {
            return handleUnilateralLatePayOnClosed(paymentOrder, request.getChannelTradeNo());
        }

        // 5. Path C: Duplicate callback for already-processed payment (PAY_SUCCESS / PAY_REFUNDING / PAY_REFUNDED)
        log.info("Idempotent ACK for duplicate payment callback: payNo={}, status={}",
                paymentOrder.getPayNo(), currentStatus);
        return CALLBACK_ACK;
    }

    /**
     * Handles delayed channel payment callback arriving after payment order was already PAY_CLOSED(30).
     * Atomically transitions PAY_CLOSED(30) -> PAY_REFUNDING(40), records incoming PAY ledger entries,
     * and invokes RefundService to complete original-route refund, reverse ledger entries,
     * advance to PAY_REFUNDED(50), and write TOPIC_REFUND_SUCCESS Outbox.
     */
    private String handleUnilateralLatePayOnClosed(PaymentOrderEntity paymentOrder, String channelTradeNo) {
        PaymentStatus.PAY_CLOSED.assertCanTransitionTo(PaymentStatus.PAY_REFUNDING);
        LocalDateTime paidAt = LocalDateTime.now();
        int updated = paymentOrderMapper.casMarkRefundingWithChannelTradeNo(
                paymentOrder.getPayNo(),
                PaymentStatus.PAY_CLOSED.getCode(),
                PaymentStatus.PAY_REFUNDING.getCode(),
                channelTradeNo,
                paidAt);

        if (updated == 0) {
            log.info("Concurrent late callback on PAY_CLOSED already handled: payNo={}", paymentOrder.getPayNo());
            return CALLBACK_ACK;
        }

        paymentOrder.setStatus(PaymentStatus.PAY_REFUNDING.getCode());
        paymentOrder.setChannelTradeNo(channelTradeNo);
        paymentOrder.setPaidAt(paidAt);

        // Channel actually collected funds -> record incoming PAY ledger pair first
        doubleEntryLedgerService.recordPaymentEntries(
                paymentOrder.getPayNo(), paymentOrder.getOrderNo(), paymentOrder.getAmountFen());

        // Immediately orchestrate idempotent original-route refund & reversal pair (net escrow -> 0)
        refundService.executeRefundWithinTransaction(
                paymentOrder, RefundReason.LATE_PAY_CONFLICT, paymentOrder.getAmountFen());

        log.warn("Unilateral late payment on PAY_CLOSED auto-reversed: payNo={}, orderNo={}, channelTradeNo={}",
                paymentOrder.getPayNo(), paymentOrder.getOrderNo(), channelTradeNo);
        return CALLBACK_ACK;
    }
}
