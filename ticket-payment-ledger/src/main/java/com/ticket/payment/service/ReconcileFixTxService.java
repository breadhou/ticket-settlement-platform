package com.ticket.payment.service;

import com.ticket.common.core.enums.PaymentStatus;
import com.ticket.common.core.enums.RefundReason;
import com.ticket.common.mq.constants.MqTopicConstants;
import com.ticket.common.mq.event.PaymentSuccessEvent;
import com.ticket.common.mq.trace.TraceIdMqHelper;
import com.ticket.payment.entity.MockChannelBillEntity;
import com.ticket.payment.entity.PaymentOrderEntity;
import com.ticket.payment.mapper.PaymentOrderMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.time.ZoneId;

/**
 * Isolated per-item transactional repair service invoked by ReconcileService.
 * Keeps each self-heal repair atomic so a single failure never rolls back the batch.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ReconcileFixTxService {

    private final PaymentOrderMapper paymentOrderMapper;
    private final DoubleEntryLedgerService doubleEntryLedgerService;
    private final OutboxService outboxService;
    private final RefundService refundService;

    /**
     * Auto-fixes CHANNEL_MORE when the remote order is still UNPAID and not expired:
     * CAS PAY_INIT(10) -> PAY_SUCCESS(20), write PAY double-entry ledger, and write TOPIC_PAYMENT_SUCCESS Outbox.
     */
    @Transactional(rollbackFor = Exception.class)
    public boolean complementPaymentSuccess(PaymentOrderEntity localPay, MockChannelBillEntity channelBill) {
        PaymentStatus.PAY_INIT.assertCanTransitionTo(PaymentStatus.PAY_SUCCESS);
        LocalDateTime paidAt = channelBill.getTradeTime() != null ? channelBill.getTradeTime() : LocalDateTime.now();

        int updated = paymentOrderMapper.casMarkPaid(
                localPay.getPayNo(),
                PaymentStatus.PAY_INIT.getCode(),
                PaymentStatus.PAY_SUCCESS.getCode(),
                channelBill.getChannelTradeNo(),
                paidAt);

        if (updated == 0) {
            PaymentOrderEntity latest = paymentOrderMapper.selectByPayNo(localPay.getPayNo());
            if (latest != null && latest.getStatus() == PaymentStatus.PAY_SUCCESS.getCode()) {
                log.info("Reconcile complement already applied concurrently: payNo={}", localPay.getPayNo());
                return true;
            }
            return false;
        }

        doubleEntryLedgerService.recordPaymentEntries(
                localPay.getPayNo(), localPay.getOrderNo(), channelBill.getAmountFen());

        long paidAtEpochMs = paidAt.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();
        PaymentSuccessEvent event = PaymentSuccessEvent.builder()
                .payNo(localPay.getPayNo())
                .orderNo(localPay.getOrderNo())
                .userId(localPay.getUserId())
                .channelTradeNo(channelBill.getChannelTradeNo())
                .amountFen(channelBill.getAmountFen())
                .paidAtEpochMs(paidAtEpochMs)
                .traceId(TraceIdMqHelper.currentTraceIdOrGenerate())
                .build();

        outboxService.saveOutboxMessage(
                OutboxService.BIZ_TYPE_PAY_SUCCESS,
                localPay.getPayNo(),
                MqTopicConstants.TOPIC_PAYMENT_SUCCESS,
                "",
                event);

        log.info("Reconcile auto-fixed CHANNEL_MORE via complement pay: payNo={}, orderNo={}, channelTradeNo={}",
                localPay.getPayNo(), localPay.getOrderNo(), channelBill.getChannelTradeNo());
        return true;
    }

    /**
     * Auto-fixes CHANNEL_MORE (dropped callback) when remote order is already CLOSED/CANCELLED/EXPIRED,
     * or CONFLICT_UNREFUNDED when local payment is PAY_CLOSED(30).
     * Strictly follows PaymentStatus state machine: (PAY_INIT -> PAY_CLOSED) -> PAY_REFUNDING -> PAY_REFUNDED.
     */
    @Transactional(rollbackFor = Exception.class)
    public boolean autoRefundChannelMoreOrClosed(PaymentOrderEntity localPay, MockChannelBillEntity channelBill) {
        PaymentStatus status = PaymentStatus.fromCode(localPay.getStatus());
        LocalDateTime paidAt = channelBill.getTradeTime() != null ? channelBill.getTradeTime() : LocalDateTime.now();

        if (status == PaymentStatus.PAY_INIT) {
            PaymentStatus.PAY_INIT.assertCanTransitionTo(PaymentStatus.PAY_CLOSED);
            paymentOrderMapper.casUpdateStatus(
                    localPay.getPayNo(),
                    PaymentStatus.PAY_INIT.getCode(),
                    PaymentStatus.PAY_CLOSED.getCode());
            status = PaymentStatus.PAY_CLOSED;
        }

        if (status == PaymentStatus.PAY_CLOSED) {
            PaymentStatus.PAY_CLOSED.assertCanTransitionTo(PaymentStatus.PAY_REFUNDING);
            int updated = paymentOrderMapper.casMarkRefundingWithChannelTradeNo(
                    localPay.getPayNo(),
                    PaymentStatus.PAY_CLOSED.getCode(),
                    PaymentStatus.PAY_REFUNDING.getCode(),
                    channelBill.getChannelTradeNo(),
                    paidAt);
            if (updated == 0) {
                PaymentOrderEntity latest = paymentOrderMapper.selectByPayNo(localPay.getPayNo());
                if (latest != null && latest.getStatus() == PaymentStatus.PAY_REFUNDED.getCode()) {
                    return true;
                }
                if (latest == null || latest.getStatus() != PaymentStatus.PAY_REFUNDING.getCode()) {
                    return false;
                }
            }
            localPay.setStatus(PaymentStatus.PAY_REFUNDING.getCode());
            localPay.setChannelTradeNo(channelBill.getChannelTradeNo());
            localPay.setPaidAt(paidAt);

            // Channel collected funds; record incoming PAY ledger pair idempotently before reversing
            doubleEntryLedgerService.recordPaymentEntries(
                    localPay.getPayNo(), localPay.getOrderNo(), channelBill.getAmountFen());

            refundService.executeRefundWithinTransaction(
                    localPay, RefundReason.RECONCILE_FIX, channelBill.getAmountFen());
            return true;
        }

        if (status == PaymentStatus.PAY_SUCCESS || status == PaymentStatus.PAY_REFUNDING) {
            refundService.processRefundForPayment(
                    localPay, RefundReason.RECONCILE_FIX, channelBill.getAmountFen());
            return true;
        }

        return status == PaymentStatus.PAY_REFUNDED;
    }

    /**
     * Auto-fixes CONFLICT_UNREFUNDED when local payment is PAY_SUCCESS(20) / PAY_REFUNDING(40)
     * but remote order is CLOSED/CANCELLED without a completed refund.
     */
    @Transactional(rollbackFor = Exception.class)
    public boolean autoRefundConflictOrder(PaymentOrderEntity localPay, long channelAmountFen) {
        refundService.processRefundForPayment(localPay, RefundReason.RECONCILE_FIX, channelAmountFen);
        return true;
    }
}
