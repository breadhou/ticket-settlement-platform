package com.ticket.payment.service;

import com.ticket.common.api.client.OrderQueryFeignClient;
import com.ticket.common.api.dto.OrderSnapshotDTO;
import com.ticket.common.core.enums.OrderStatus;
import com.ticket.common.core.enums.PaymentStatus;
import com.ticket.common.core.enums.ReconcileDiffType;
import com.ticket.common.core.enums.RefundStatus;
import com.ticket.common.core.id.SnowflakeIdGenerator;
import com.ticket.common.core.result.Result;
import com.ticket.payment.dto.ReconcileTriggerResponse;
import com.ticket.payment.entity.MockChannelBillEntity;
import com.ticket.payment.entity.PaymentOrderEntity;
import com.ticket.payment.entity.ReconcileBatchEntity;
import com.ticket.payment.entity.ReconcileDiffEntity;
import com.ticket.payment.entity.RefundOrderEntity;
import com.ticket.payment.mapper.MockChannelBillMapper;
import com.ticket.payment.mapper.PaymentOrderMapper;
import com.ticket.payment.mapper.ReconcileBatchMapper;
import com.ticket.payment.mapper.ReconcileDiffMapper;
import com.ticket.payment.mapper.RefundOrderMapper;
import com.ticket.payment.metrics.PaymentMetrics;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Near-real-time & T+1 offline financial reconciliation and self-healing engine (AC-5.5, AC-E2E.3).
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ReconcileService {

    public static final int HANDLE_PENDING = 0;
    public static final int HANDLE_AUTO_FIXED = 1;
    public static final int HANDLE_MANUAL_INTERVENE = 2;

    public static final int BATCH_RUNNING = 0;
    public static final int BATCH_COMPLETED = 1;
    public static final int BATCH_FAILED = 2;

    private static final DateTimeFormatter BATCH_DATE_FMT = DateTimeFormatter.BASIC_ISO_DATE;

    private final MockChannelBillMapper mockChannelBillMapper;
    private final PaymentOrderMapper paymentOrderMapper;
    private final RefundOrderMapper refundOrderMapper;
    private final ReconcileBatchMapper reconcileBatchMapper;
    private final ReconcileDiffMapper reconcileDiffMapper;
    private final OrderQueryFeignClient orderQueryFeignClient;
    private final ReconcileFixTxService reconcileFixTxService;
    private final SnowflakeIdGenerator snowflakeIdGenerator;
    private final PaymentMetrics paymentMetrics;

    /**
     * Executes full hash-alignment reconciliation for the given billDate and attempts automatic self-healing
     * for CHANNEL_MORE and CONFLICT_UNREFUNDED while escalating LOCAL_MORE / AMOUNT_DIFF to MANUAL_INTERVENE.
     */
    public ReconcileTriggerResponse reconcile(LocalDate billDate) {
        LocalDate targetDate = billDate != null ? billDate : LocalDate.now();
        String batchNo = buildBatchNo(targetDate);
        LocalDateTime startedAt = LocalDateTime.now();

        ReconcileBatchEntity batch = ReconcileBatchEntity.builder()
                .batchNo(batchNo)
                .billDate(targetDate)
                .totalCount(0)
                .matchedCount(0)
                .diffCount(0)
                .autoFixedCount(0)
                .status(BATCH_RUNNING)
                .startedAt(startedAt)
                .createdAt(startedAt)
                .updatedAt(startedAt)
                .build();
        reconcileBatchMapper.insert(batch);

        int totalChecked = 0;
        int matchedCount = 0;
        int diffCount = 0;
        int autoFixedCount = 0;
        int manualCount = 0;

        try {
            List<MockChannelBillEntity> channelPayBills =
                    mockChannelBillMapper.selectByBillDateAndType(targetDate, DoubleEntryLedgerService.BIZ_TYPE_PAY);
            List<PaymentOrderEntity> localPayments = paymentOrderMapper.selectByCreatedDateRange(
                    targetDate.atStartOfDay(), targetDate.plusDays(1).atStartOfDay());

            Map<String, MockChannelBillEntity> channelMap = new LinkedHashMap<>();
            if (channelPayBills != null) {
                for (MockChannelBillEntity bill : channelPayBills) {
                    channelMap.put(bill.getMchBizNo(), bill);
                }
            }

            Map<String, PaymentOrderEntity> localMap = new LinkedHashMap<>();
            if (localPayments != null) {
                for (PaymentOrderEntity pay : localPayments) {
                    localMap.put(pay.getPayNo(), pay);
                }
            }

            Set<String> allPayNos = new LinkedHashSet<>();
            allPayNos.addAll(channelMap.keySet());
            allPayNos.addAll(localMap.keySet());

            for (String payNo : allPayNos) {
                MockChannelBillEntity channelBill = channelMap.get(payNo);
                PaymentOrderEntity localPay = localMap.get(payNo);

                // Cross-day lookup when channel settled a payment created on another date
                if (channelBill != null && localPay == null) {
                    localPay = paymentOrderMapper.selectByPayNo(payNo);
                }

                // Case A: Channel bill exists, local payment missing
                if (channelBill != null && localPay == null) {
                    totalChecked++;
                    diffCount++;
                    manualCount++;
                    saveDiffAndRecordMetric(
                            batchNo, payNo, "", ReconcileDiffType.CHANNEL_MORE,
                            channelBill.getAmountFen(), 0L, HANDLE_MANUAL_INTERVENE,
                            "渠道已扣款但本地缺失支付单，需人工核查补录");
                    continue;
                }

                // Case B: No channel bill on targetDate, local payment exists
                if (channelBill == null) {
                    if (isLocalPaidOrRefunding(localPay)) {
                        // Double-check across dates before flagging LOCAL_MORE
                        MockChannelBillEntity crossDayBill = mockChannelBillMapper.selectPayBillByMchBizNo(payNo);
                        if (crossDayBill != null) {
                            totalChecked++;
                            matchedCount++;
                            continue;
                        }
                        totalChecked++;
                        diffCount++;
                        manualCount++;
                        saveDiffAndRecordMetric(
                                batchNo, payNo, localPay.getOrderNo(), ReconcileDiffType.LOCAL_MORE,
                                0L, localPay.getAmountFen(), HANDLE_MANUAL_INTERVENE,
                                "短款：本地支付单已记成功/退款，但渠道账单无对应收款记录");
                    }
                    continue;
                }

                // Case C: Both channel PAY bill and local payment order exist
                totalChecked++;

                // C1: Amount mismatch -> MANUAL_INTERVENE
                if (!Objects.equals(channelBill.getAmountFen(), localPay.getAmountFen())) {
                    diffCount++;
                    manualCount++;
                    saveDiffAndRecordMetric(
                            batchNo, payNo, localPay.getOrderNo(), ReconcileDiffType.AMOUNT_DIFF,
                            channelBill.getAmountFen(), localPay.getAmountFen(), HANDLE_MANUAL_INTERVENE,
                            String.format("金额不符：渠道=%d分，本地=%d分",
                                    channelBill.getAmountFen(), localPay.getAmountFen()));
                    continue;
                }

                PaymentStatus localStatus = PaymentStatus.fromCode(localPay.getStatus());

                // C2: Dropped callback (CHANNEL_MORE: channel paid, local still PAY_INIT)
                if (localStatus == PaymentStatus.PAY_INIT) {
                    diffCount++;
                    boolean fixed = repairChannelMoreOnPayInit(batchNo, localPay, channelBill);
                    if (fixed) {
                        autoFixedCount++;
                    } else {
                        manualCount++;
                    }
                    continue;
                }

                // C3: Local payment closed (PAY_CLOSED) while channel actually collected money
                if (localStatus == PaymentStatus.PAY_CLOSED) {
                    if (hasCompletedRefund(localPay.getOrderNo())) {
                        matchedCount++;
                        continue;
                    }
                    diffCount++;
                    boolean fixed = repairConflictUnrefundedClosed(batchNo, localPay, channelBill);
                    if (fixed) {
                        autoFixedCount++;
                    } else {
                        manualCount++;
                    }
                    continue;
                }

                // C4: Local payment PAY_SUCCESS -> verify remote order did not close without refund
                if (localStatus == PaymentStatus.PAY_SUCCESS) {
                    OrderSnapshotDTO orderSnapshot = fetchOrderSnapshotSafely(localPay.getOrderNo());
                    if (orderSnapshot != null && isOrderClosedOrCancelled(orderSnapshot.getStatus())) {
                        if (!hasCompletedRefund(localPay.getOrderNo())) {
                            diffCount++;
                            boolean fixed = repairConflictUnrefundedPaid(batchNo, localPay, channelBill);
                            if (fixed) {
                                autoFixedCount++;
                            } else {
                                manualCount++;
                            }
                            continue;
                        }
                    }
                    matchedCount++;
                    continue;
                }

                // C5: Local payment PAY_REFUNDING -> finish refund if stuck without SUCCESS refund
                if (localStatus == PaymentStatus.PAY_REFUNDING) {
                    if (!hasCompletedRefund(localPay.getOrderNo())) {
                        diffCount++;
                        boolean fixed = repairConflictUnrefundedPaid(batchNo, localPay, channelBill);
                        if (fixed) {
                            autoFixedCount++;
                        } else {
                            manualCount++;
                        }
                        continue;
                    }
                    matchedCount++;
                    continue;
                }

                // C6: PAY_REFUNDED -> already reversed & balanced
                matchedCount++;
            }

            reconcileBatchMapper.updateSummary(
                    batchNo, totalChecked, matchedCount, diffCount, autoFixedCount,
                    BATCH_COMPLETED, LocalDateTime.now());

            log.info("Reconciliation batch completed: batchNo={}, billDate={}, total={}, matched={}, diff={}, autoFixed={}, manual={}",
                    batchNo, targetDate, totalChecked, matchedCount, diffCount, autoFixedCount, manualCount);

            return ReconcileTriggerResponse.builder()
                    .batchNo(batchNo)
                    .billDate(targetDate.toString())
                    .totalChecked(totalChecked)
                    .matchedCount(matchedCount)
                    .diffCount(diffCount)
                    .autoFixedCount(autoFixedCount)
                    .manualCount(manualCount)
                    .build();
        } catch (Exception ex) {
            log.error("Reconciliation batch failed: batchNo={}, billDate={}", batchNo, targetDate, ex);
            reconcileBatchMapper.updateSummary(
                    batchNo, totalChecked, matchedCount, diffCount, autoFixedCount,
                    BATCH_FAILED, LocalDateTime.now());
            throw ex;
        }
    }

    private boolean repairChannelMoreOnPayInit(
            String batchNo, PaymentOrderEntity localPay, MockChannelBillEntity channelBill) {
        OrderSnapshotDTO order = fetchOrderSnapshotSafely(localPay.getOrderNo());
        if (order == null) {
            saveDiffAndRecordMetric(
                    batchNo, localPay.getPayNo(), localPay.getOrderNo(), ReconcileDiffType.CHANNEL_MORE,
                    channelBill.getAmountFen(), localPay.getAmountFen(), HANDLE_MANUAL_INTERVENE,
                    "长款掉单但查询订单快照失败，转人工核查");
            return false;
        }

        boolean unpaidAndNotExpired = Objects.equals(order.getStatus(), OrderStatus.UNPAID.getCode())
                && (order.getExpireTime() == null || !order.getExpireTime().isBefore(LocalDateTime.now()));

        try {
            if (unpaidAndNotExpired) {
                boolean ok = reconcileFixTxService.complementPaymentSuccess(localPay, channelBill);
                if (ok) {
                    saveDiffAndRecordMetric(
                            batchNo, localPay.getPayNo(), localPay.getOrderNo(), ReconcileDiffType.CHANNEL_MORE,
                            channelBill.getAmountFen(), localPay.getAmountFen(), HANDLE_AUTO_FIXED,
                            "长款掉单自动补推 PAY_SUCCESS、入账复式分录并投递 TOPIC_PAYMENT_SUCCESS");
                    return true;
                }
            } else if (isOrderClosedOrCancelled(order.getStatus())
                    || (Objects.equals(order.getStatus(), OrderStatus.UNPAID.getCode())
                        && order.getExpireTime() != null
                        && order.getExpireTime().isBefore(LocalDateTime.now()))) {
                boolean ok = reconcileFixTxService.autoRefundChannelMoreOrClosed(localPay, channelBill);
                if (ok) {
                    saveDiffAndRecordMetric(
                            batchNo, localPay.getPayNo(), localPay.getOrderNo(), ReconcileDiffType.CHANNEL_MORE,
                            channelBill.getAmountFen(), localPay.getAmountFen(), HANDLE_AUTO_FIXED,
                            "长款掉单且订单已关单/过期，已自动原路退款冲正并投递 TOPIC_REFUND_SUCCESS");
                    return true;
                }
            }
        } catch (Exception ex) {
            log.error("Auto-fix CHANNEL_MORE failed for payNo={}", localPay.getPayNo(), ex);
        }

        saveDiffAndRecordMetric(
                batchNo, localPay.getPayNo(), localPay.getOrderNo(), ReconcileDiffType.CHANNEL_MORE,
                channelBill.getAmountFen(), localPay.getAmountFen(), HANDLE_MANUAL_INTERVENE,
                "长款掉单自动修复未成功，转人工介入: orderStatus=" + order.getStatus());
        return false;
    }

    private boolean repairConflictUnrefundedClosed(
            String batchNo, PaymentOrderEntity localPay, MockChannelBillEntity channelBill) {
        try {
            boolean ok = reconcileFixTxService.autoRefundChannelMoreOrClosed(localPay, channelBill);
            if (ok) {
                saveDiffAndRecordMetric(
                        batchNo, localPay.getPayNo(), localPay.getOrderNo(), ReconcileDiffType.CONFLICT_UNREFUNDED,
                        channelBill.getAmountFen(), localPay.getAmountFen(), HANDLE_AUTO_FIXED,
                        "支付单已关闭但渠道已扣款，对账自动触发 RECONCILE_FIX 原路退款闭环");
                return true;
            }
        } catch (Exception ex) {
            log.error("Auto-fix CONFLICT_UNREFUNDED (PAY_CLOSED) failed for payNo={}", localPay.getPayNo(), ex);
        }
        saveDiffAndRecordMetric(
                batchNo, localPay.getPayNo(), localPay.getOrderNo(), ReconcileDiffType.CONFLICT_UNREFUNDED,
                channelBill.getAmountFen(), localPay.getAmountFen(), HANDLE_MANUAL_INTERVENE,
                "支付单关闭冲突自动补退失败，转人工介入");
        return false;
    }

    private boolean repairConflictUnrefundedPaid(
            String batchNo, PaymentOrderEntity localPay, MockChannelBillEntity channelBill) {
        try {
            boolean ok = reconcileFixTxService.autoRefundConflictOrder(localPay, channelBill.getAmountFen());
            if (ok) {
                saveDiffAndRecordMetric(
                        batchNo, localPay.getPayNo(), localPay.getOrderNo(), ReconcileDiffType.CONFLICT_UNREFUNDED,
                        channelBill.getAmountFen(), localPay.getAmountFen(), HANDLE_AUTO_FIXED,
                        "渠道已收款但订单已关闭/取消且无退款单，对账自动触发 RECONCILE_FIX 原路退款闭环");
                return true;
            }
        } catch (Exception ex) {
            log.error("Auto-fix CONFLICT_UNREFUNDED (PAY_SUCCESS) failed for payNo={}", localPay.getPayNo(), ex);
        }
        saveDiffAndRecordMetric(
                batchNo, localPay.getPayNo(), localPay.getOrderNo(), ReconcileDiffType.CONFLICT_UNREFUNDED,
                channelBill.getAmountFen(), localPay.getAmountFen(), HANDLE_MANUAL_INTERVENE,
                "关单冲突未退自动补退失败，转人工介入");
        return false;
    }

    private void saveDiffAndRecordMetric(
            String batchNo,
            String payNo,
            String orderNo,
            ReconcileDiffType diffType,
            long channelAmountFen,
            long localAmountFen,
            int handleStatus,
            String remark) {
        ReconcileDiffEntity existing = reconcileDiffMapper.selectByPayNoAndDiffType(payNo, diffType.name());
        if (existing != null) {
            reconcileDiffMapper.updateHandleResult(existing.getId(), batchNo, handleStatus, remark);
        } else {
            LocalDateTime now = LocalDateTime.now();
            ReconcileDiffEntity entity = ReconcileDiffEntity.builder()
                    .batchNo(batchNo)
                    .payNo(payNo)
                    .orderNo(orderNo == null ? "" : orderNo)
                    .diffType(diffType.name())
                    .channelAmountFen(Math.max(0L, channelAmountFen))
                    .localAmountFen(Math.max(0L, localAmountFen))
                    .handleStatus(handleStatus)
                    .remark(remark)
                    .createdAt(now)
                    .updatedAt(now)
                    .build();
            try {
                reconcileDiffMapper.insert(entity);
            } catch (DuplicateKeyException ex) {
                ReconcileDiffEntity concurrent = reconcileDiffMapper.selectByPayNoAndDiffType(payNo, diffType.name());
                if (concurrent != null) {
                    reconcileDiffMapper.updateHandleResult(concurrent.getId(), batchNo, handleStatus, remark);
                }
            }
        }

        paymentMetrics.recordReconcileDiff(diffType.name(), handleStatusLabel(handleStatus));
    }

    private OrderSnapshotDTO fetchOrderSnapshotSafely(String orderNo) {
        try {
            Result<OrderSnapshotDTO> result = orderQueryFeignClient.getOrderSnapshot(orderNo);
            if (result != null && result.isSuccess()) {
                return result.getData();
            }
            log.warn("OrderQueryFeignClient returned non-success for orderNo={}: {}", orderNo, result);
            return null;
        } catch (Exception ex) {
            log.warn("OrderQueryFeignClient call failed for orderNo={}: {}", orderNo, ex.getMessage());
            return null;
        }
    }

    private boolean hasCompletedRefund(String orderNo) {
        RefundOrderEntity refund = refundOrderMapper.selectByOrderNo(orderNo);
        return refund != null && Objects.equals(refund.getStatus(), RefundStatus.SUCCESS.getCode());
    }

    private boolean isLocalPaidOrRefunding(PaymentOrderEntity pay) {
        if (pay == null || pay.getStatus() == null) {
            return false;
        }
        int status = pay.getStatus();
        return status == PaymentStatus.PAY_SUCCESS.getCode()
                || status == PaymentStatus.PAY_REFUNDING.getCode()
                || status == PaymentStatus.PAY_REFUNDED.getCode();
    }

    private boolean isOrderClosedOrCancelled(Integer statusCode) {
        if (statusCode == null) {
            return false;
        }
        return statusCode == OrderStatus.CLOSED.getCode() || statusCode == OrderStatus.CANCELLED.getCode();
    }

    private String buildBatchNo(LocalDate billDate) {
        long suffix = Math.floorMod(snowflakeIdGenerator.nextId(), 1_000_000L);
        return "REC" + billDate.format(BATCH_DATE_FMT) + String.format("%06d", suffix);
    }

    private String handleStatusLabel(int handleStatus) {
        return switch (handleStatus) {
            case HANDLE_AUTO_FIXED -> "AUTO_FIXED";
            case HANDLE_MANUAL_INTERVENE -> "MANUAL_INTERVENE";
            default -> "PENDING";
        };
    }
}
