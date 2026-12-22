package com.ticket.payment;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ticket.common.api.client.OrderQueryFeignClient;
import com.ticket.common.api.dto.OrderSnapshotDTO;
import com.ticket.common.core.enums.OrderStatus;
import com.ticket.common.core.enums.OutboxStatus;
import com.ticket.common.core.enums.PaymentStatus;
import com.ticket.common.core.enums.ReconcileDiffType;
import com.ticket.common.core.enums.RefundStatus;
import com.ticket.common.core.id.SnowflakeIdGenerator;
import com.ticket.common.core.result.Result;
import com.ticket.common.core.trace.MdcTaskDecorator;
import com.ticket.common.mq.constants.MqTopicConstants;
import com.ticket.payment.config.PaymentProperties;
import com.ticket.payment.controller.ReconcileController;
import com.ticket.payment.dto.MockChannelPayRequest;
import com.ticket.payment.dto.MockChannelPayResponse;
import com.ticket.payment.dto.ReconcileTriggerRequest;
import com.ticket.payment.dto.ReconcileTriggerResponse;
import com.ticket.payment.entity.LedgerEntryEntity;
import com.ticket.payment.entity.MockChannelBillEntity;
import com.ticket.payment.entity.OutboxMessageEntity;
import com.ticket.payment.entity.PaymentOrderEntity;
import com.ticket.payment.entity.ReconcileBatchEntity;
import com.ticket.payment.entity.ReconcileDiffEntity;
import com.ticket.payment.entity.RefundOrderEntity;
import com.ticket.payment.mapper.LedgerEntryMapper;
import com.ticket.payment.mapper.MockChannelBillMapper;
import com.ticket.payment.mapper.MqConsumeLogMapper;
import com.ticket.payment.mapper.OutboxMessageMapper;
import com.ticket.payment.mapper.PaymentOrderMapper;
import com.ticket.payment.mapper.ReconcileBatchMapper;
import com.ticket.payment.mapper.ReconcileDiffMapper;
import com.ticket.payment.mapper.RefundOrderMapper;
import com.ticket.payment.metrics.PaymentMetrics;
import com.ticket.payment.scheduler.OutboxRelayScheduler;
import com.ticket.payment.service.DoubleEntryLedgerService;
import com.ticket.payment.service.MockChannelService;
import com.ticket.payment.service.OutboxService;
import com.ticket.payment.service.PaymentCallbackService;
import com.ticket.payment.service.ReconcileFixTxService;
import com.ticket.payment.service.ReconcileService;
import com.ticket.payment.service.RefundService;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.apache.rocketmq.spring.core.RocketMQTemplate;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.messaging.Message;
import org.springframework.scheduling.TaskScheduler;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executor;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * Verifies AC-5.2 (dropCallback fault injection), AC-5.5 & Drill 3 (AC-E2E.3 offline reconciliation self-heal
 * for CHANNEL_MORE + CONFLICT_UNREFUNDED and MANUAL_INTERVENE for LOCAL_MORE / AMOUNT_DIFF),
 * ReconcileController query+body compatibility with chaos_drills.ps1, and OutboxRelayScheduler.
 */
@ExtendWith(MockitoExtension.class)
class MockChannelAndReconcileDrillTest {

    @Mock
    private PaymentOrderMapper paymentOrderMapper;
    @Mock
    private RefundOrderMapper refundOrderMapper;
    @Mock
    private LedgerEntryMapper ledgerEntryMapper;
    @Mock
    private MockChannelBillMapper mockChannelBillMapper;
    @Mock
    private ReconcileBatchMapper reconcileBatchMapper;
    @Mock
    private ReconcileDiffMapper reconcileDiffMapper;
    @Mock
    private OutboxMessageMapper outboxMessageMapper;
    @Mock
    private MqConsumeLogMapper mqConsumeLogMapper;
    @Mock
    private OrderQueryFeignClient orderQueryFeignClient;
    @Mock
    private PaymentCallbackService paymentCallbackService;
    @Mock
    private TaskScheduler mockCallbackScheduler;
    @Mock
    private ObjectProvider<RocketMQTemplate> rocketMQTemplateProvider;
    @Mock
    private RocketMQTemplate rocketMQTemplate;

    private SimpleMeterRegistry meterRegistry;
    private PaymentMetrics paymentMetrics;
    private PaymentProperties paymentProperties;
    private MockChannelService mockChannelService;
    private ReconcileService reconcileService;
    private ReconcileController reconcileController;
    private OutboxRelayScheduler outboxRelayScheduler;

    @BeforeEach
    void setUp() {
        meterRegistry = new SimpleMeterRegistry();
        paymentMetrics = new PaymentMetrics(meterRegistry);
        paymentProperties = new PaymentProperties();
        SnowflakeIdGenerator snowflake = new SnowflakeIdGenerator(1, 4);
        ObjectMapper objectMapper = new ObjectMapper();

        DoubleEntryLedgerService ledgerService = new DoubleEntryLedgerService(ledgerEntryMapper, snowflake);
        OutboxService outboxService = new OutboxService(outboxMessageMapper, snowflake, objectMapper, paymentMetrics);
        RefundService refundService = new RefundService(
                paymentOrderMapper, refundOrderMapper, mockChannelBillMapper, mqConsumeLogMapper,
                ledgerService, outboxService, snowflake, paymentMetrics);
        ReconcileFixTxService fixTxService = new ReconcileFixTxService(
                paymentOrderMapper, ledgerService, outboxService, refundService);

        Executor directExecutor = Runnable::run;
        mockChannelService = new MockChannelService(
                paymentOrderMapper, mockChannelBillMapper, paymentCallbackService,
                snowflake, paymentProperties, new MdcTaskDecorator(), directExecutor, mockCallbackScheduler);

        reconcileService = new ReconcileService(
                mockChannelBillMapper, paymentOrderMapper, refundOrderMapper,
                reconcileBatchMapper, reconcileDiffMapper, orderQueryFeignClient,
                fixTxService, snowflake, paymentMetrics);

        reconcileController = new ReconcileController(reconcileService);
        outboxRelayScheduler = new OutboxRelayScheduler(
                outboxMessageMapper, rocketMQTemplateProvider, paymentProperties, paymentMetrics);
    }

    /**
     * Drill 3 (AC-5.2 + AC-5.5 + AC-E2E.3):
     * 1) Mock channel injects dropCallback=true -> channel bill written, callback dropped.
     * 2) Reconciliation engine runs across 5 payments:
     *    - PAY_DROP_UNPAID (CHANNEL_MORE + UNPAID order) -> AUTO_FIXED via complement pay + TOPIC_PAYMENT_SUCCESS
     *    - PAY_DROP_CLOSED (CHANNEL_MORE + CLOSED order) -> AUTO_FIXED via unilateral refund + TOPIC_REFUND_SUCCESS (net escrow = 0)
     *    - PAY_CONFLICT    (CONFLICT_UNREFUNDED: PAY_SUCCESS + CLOSED order) -> AUTO_FIXED via RECONCILE_FIX refund
     *    - PAY_LOCAL_MORE  (LOCAL_MORE: PAY_SUCCESS with no channel bill) -> MANUAL_INTERVENE
     *    - PAY_AMT_DIFF    (AMOUNT_DIFF: channel 38000 vs local 76000) -> MANUAL_INTERVENE
     */
    @Test
    void drill3DropCallbackAndReconcileSelfHealAllDiffTypes() {
        LocalDate billDate = LocalDate.now();
        List<MockChannelBillEntity> channelPayBills = new ArrayList<>();
        List<LedgerEntryEntity> ledgerRows = new ArrayList<>();
        List<OutboxMessageEntity> outboxRows = new ArrayList<>();
        List<ReconcileDiffEntity> diffRows = new ArrayList<>();
        Map<String, PaymentOrderEntity> payStore = new HashMap<>();
        Map<String, RefundOrderEntity> refundStore = new HashMap<>();

        // Seed payment 1: PAY_DROP_UNPAID (will be hit with dropCallback=true)
        PaymentOrderEntity dropUnpaid = PaymentOrderEntity.builder()
                .payNo("PAY_DROP_UNPAID").orderNo("ORD_DROP_UNPAID").userId(10001L)
                .amountFen(38000L).status(PaymentStatus.PAY_INIT.getCode()).build();
        payStore.put(dropUnpaid.getPayNo(), dropUnpaid);

        when(paymentOrderMapper.selectByPayNo(anyString())).thenAnswer(inv -> payStore.get(inv.getArgument(0)));
        when(mockChannelBillMapper.selectByChannelTradeNo(anyString())).thenReturn(null);
        when(mockChannelBillMapper.insert(any(MockChannelBillEntity.class))).thenAnswer(inv -> {
            MockChannelBillEntity bill = inv.getArgument(0);
            if ("PAY".equals(bill.getBillType())) {
                channelPayBills.add(bill);
            }
            return 1;
        });

        // Step 1: Inject dropCallback=true via MockChannelService (matches chaos_drills.ps1 Drill 3!)
        MockChannelPayResponse dropResp = mockChannelService.simulatePay(MockChannelPayRequest.builder()
                .payNo("PAY_DROP_UNPAID")
                .orderNo("ORD_DROP_UNPAID")
                .amountFen(38000L)
                .delaySeconds(0)
                .repeatCount(1)
                .dropCallback(true)
                .channelTradeNo("CH_DROP_PAY_DROP_UNPAID")
                .build());

        assertTrue(dropResp.getDropCallback());
        assertEquals(0, dropResp.getScheduledCallbacks());
        assertEquals("CH_DROP_PAY_DROP_UNPAID", dropResp.getChannelTradeNo());
        verify(paymentCallbackService, never()).handleCallback(any());
        assertEquals(1, channelPayBills.size());

        // Seed payment 2: PAY_DROP_CLOSED (CHANNEL_MORE where order already CLOSED)
        PaymentOrderEntity dropClosed = PaymentOrderEntity.builder()
                .payNo("PAY_DROP_CLOSED").orderNo("ORD_DROP_CLOSED").userId(10002L)
                .amountFen(58000L).status(PaymentStatus.PAY_INIT.getCode()).build();
        payStore.put(dropClosed.getPayNo(), dropClosed);
        channelPayBills.add(MockChannelBillEntity.builder()
                .channelTradeNo("CH_DROP_CLOSED").mchBizNo("PAY_DROP_CLOSED")
                .billType("PAY").amountFen(58000L).billDate(billDate).tradeTime(LocalDateTime.now()).build());

        // Seed payment 3: PAY_CONFLICT (CONFLICT_UNREFUNDED: local PAY_SUCCESS, order CLOSED, no refund)
        PaymentOrderEntity conflictPaid = PaymentOrderEntity.builder()
                .payNo("PAY_CONFLICT").orderNo("ORD_CONFLICT").userId(10003L)
                .amountFen(68000L).status(PaymentStatus.PAY_SUCCESS.getCode()).build();
        payStore.put(conflictPaid.getPayNo(), conflictPaid);
        channelPayBills.add(MockChannelBillEntity.builder()
                .channelTradeNo("CH_CONFLICT").mchBizNo("PAY_CONFLICT")
                .billType("PAY").amountFen(68000L).billDate(billDate).tradeTime(LocalDateTime.now()).build());

        // Seed payment 4: PAY_LOCAL_MORE (local PAY_SUCCESS, NO channel bill)
        PaymentOrderEntity localMore = PaymentOrderEntity.builder()
                .payNo("PAY_LOCAL_MORE").orderNo("ORD_LOCAL_MORE").userId(10004L)
                .amountFen(48000L).status(PaymentStatus.PAY_SUCCESS.getCode()).build();
        payStore.put(localMore.getPayNo(), localMore);

        // Seed payment 5: PAY_AMT_DIFF (channel 38000 != local 76000)
        PaymentOrderEntity amtDiff = PaymentOrderEntity.builder()
                .payNo("PAY_AMT_DIFF").orderNo("ORD_AMT_DIFF").userId(10005L)
                .amountFen(76000L).status(PaymentStatus.PAY_SUCCESS.getCode()).build();
        payStore.put(amtDiff.getPayNo(), amtDiff);
        channelPayBills.add(MockChannelBillEntity.builder()
                .channelTradeNo("CH_AMT_DIFF").mchBizNo("PAY_AMT_DIFF")
                .billType("PAY").amountFen(38000L).billDate(billDate).tradeTime(LocalDateTime.now()).build());

        // Wire mock DB behaviors for reconciliation
        when(mockChannelBillMapper.selectByBillDateAndType(billDate, "PAY")).thenReturn(channelPayBills);
        when(mockChannelBillMapper.selectPayBillByMchBizNo("PAY_LOCAL_MORE")).thenReturn(null);
        when(paymentOrderMapper.selectByCreatedDateRange(any(), any())).thenReturn(new ArrayList<>(payStore.values()));

        when(orderQueryFeignClient.getOrderSnapshot("ORD_DROP_UNPAID")).thenReturn(Result.ok(OrderSnapshotDTO.builder()
                .orderNo("ORD_DROP_UNPAID").status(OrderStatus.UNPAID.getCode())
                .expireTime(LocalDateTime.now().plusMinutes(10)).build()));
        when(orderQueryFeignClient.getOrderSnapshot("ORD_DROP_CLOSED")).thenReturn(Result.ok(OrderSnapshotDTO.builder()
                .orderNo("ORD_DROP_CLOSED").status(OrderStatus.CLOSED.getCode()).build()));
        when(orderQueryFeignClient.getOrderSnapshot("ORD_CONFLICT")).thenReturn(Result.ok(OrderSnapshotDTO.builder()
                .orderNo("ORD_CONFLICT").status(OrderStatus.CLOSED.getCode()).build()));

        when(paymentOrderMapper.casMarkPaid(anyString(), anyInt(), anyInt(), anyString(), any())).thenAnswer(inv -> {
            PaymentOrderEntity p = payStore.get(inv.getArgument(0));
            if (p != null && p.getStatus() == (int) inv.getArgument(1)) {
                p.setStatus(inv.getArgument(2));
                p.setChannelTradeNo(inv.getArgument(3));
                return 1;
            }
            return 0;
        });
        when(paymentOrderMapper.casUpdateStatus(anyString(), anyInt(), anyInt())).thenAnswer(inv -> {
            PaymentOrderEntity p = payStore.get(inv.getArgument(0));
            if (p != null && p.getStatus() == (int) inv.getArgument(1)) {
                p.setStatus(inv.getArgument(2));
                return 1;
            }
            return 0;
        });
        when(paymentOrderMapper.casMarkRefundingWithChannelTradeNo(anyString(), anyInt(), anyInt(), anyString(), any()))
                .thenAnswer(inv -> {
                    PaymentOrderEntity p = payStore.get(inv.getArgument(0));
                    if (p != null && p.getStatus() == (int) inv.getArgument(1)) {
                        p.setStatus(inv.getArgument(2));
                        p.setChannelTradeNo(inv.getArgument(3));
                        return 1;
                    }
                    return 0;
                });

        when(refundOrderMapper.selectByOrderNo(anyString())).thenAnswer(inv -> refundStore.get(inv.getArgument(0)));
        when(refundOrderMapper.insert(any(RefundOrderEntity.class))).thenAnswer(inv -> {
            RefundOrderEntity ref = inv.getArgument(0);
            refundStore.put(ref.getOrderNo(), ref);
            return 1;
        });
        when(refundOrderMapper.casUpdateStatus(anyString(), anyInt(), anyInt(), any(), any())).thenAnswer(inv -> {
            String refundNo = inv.getArgument(0);
            int expected = inv.getArgument(1);
            int target = inv.getArgument(2);
            for (RefundOrderEntity ref : refundStore.values()) {
                if (ref.getRefundNo().equals(refundNo) && ref.getStatus() == expected) {
                    ref.setStatus(target);
                    return 1;
                }
            }
            return 0;
        });

        when(ledgerEntryMapper.insert(any(LedgerEntryEntity.class))).thenAnswer(inv -> {
            ledgerRows.add(inv.getArgument(0));
            return 1;
        });
        when(outboxMessageMapper.insert(any(OutboxMessageEntity.class))).thenAnswer(inv -> {
            outboxRows.add(inv.getArgument(0));
            return 1;
        });
        when(reconcileBatchMapper.insert(any(ReconcileBatchEntity.class))).thenReturn(1);
        when(reconcileBatchMapper.updateSummary(anyString(), anyInt(), anyInt(), anyInt(), anyInt(), anyInt(), any()))
                .thenReturn(1);
        when(reconcileDiffMapper.selectByPayNoAndDiffType(anyString(), anyString())).thenReturn(null);
        when(reconcileDiffMapper.insert(any(ReconcileDiffEntity.class))).thenAnswer(inv -> {
            diffRows.add(inv.getArgument(0));
            return 1;
        });

        // Step 2: Trigger reconciliation via ReconcileController (query param + JSON body like chaos_drills.ps1)
        Result<ReconcileTriggerResponse> resp = reconcileController.trigger(
                billDate.toString(), ReconcileTriggerRequest.builder().billDate(billDate.toString()).build());

        assertTrue(resp.isSuccess());
        ReconcileTriggerResponse summary = resp.getData();
        assertEquals(5, summary.getTotalChecked());
        assertEquals(0, summary.getMatchedCount());
        assertEquals(5, summary.getDiffCount());
        assertEquals(3, summary.getAutoFixedCount(), "CHANNEL_MORE(x2) + CONFLICT_UNREFUNDED must be 100% auto-fixed");
        assertEquals(2, summary.getManualCount(), "LOCAL_MORE + AMOUNT_DIFF must be escalated to MANUAL_INTERVENE");

        // Verify payment states after self-heal
        assertEquals(PaymentStatus.PAY_SUCCESS.getCode(), dropUnpaid.getStatus());
        assertEquals(PaymentStatus.PAY_REFUNDED.getCode(), dropClosed.getStatus());
        assertEquals(PaymentStatus.PAY_REFUNDED.getCode(), conflictPaid.getStatus());

        // Verify refund orders created with RECONCILE_FIX -> SUCCESS
        assertEquals(RefundStatus.SUCCESS.getCode(), refundStore.get("ORD_DROP_CLOSED").getStatus());
        assertEquals(RefundStatus.SUCCESS.getCode(), refundStore.get("ORD_CONFLICT").getStatus());

        // Verify double-entry accounting: PAY_DROP_CLOSED has 4 entries with net escrow == 0!
        List<LedgerEntryEntity> dropClosedLedger = ledgerRows.stream()
                .filter(e -> "ORD_DROP_CLOSED".equals(e.getOrderNo()))
                .toList();
        assertEquals(4, dropClosedLedger.size());
        DoubleEntryLedgerService.assertBalanced(dropClosedLedger);
        assertEquals(0L, DoubleEntryLedgerService.calculateNetEscrowFen(dropClosedLedger));

        // Verify outbox topics emitted: 1 TOPIC_PAYMENT_SUCCESS + 2 TOPIC_REFUND_SUCCESS
        long paySuccessOutbox = outboxRows.stream()
                .filter(o -> MqTopicConstants.TOPIC_PAYMENT_SUCCESS.equals(o.getTopic())).count();
        long refundSuccessOutbox = outboxRows.stream()
                .filter(o -> MqTopicConstants.TOPIC_REFUND_SUCCESS.equals(o.getTopic())).count();
        assertEquals(1L, paySuccessOutbox);
        assertEquals(2L, refundSuccessOutbox);

        // Verify diff handle statuses
        assertEquals(5, diffRows.size());
        assertTrue(diffRows.stream().anyMatch(d ->
                "PAY_DROP_UNPAID".equals(d.getPayNo())
                        && ReconcileDiffType.CHANNEL_MORE.name().equals(d.getDiffType())
                        && d.getHandleStatus() == ReconcileService.HANDLE_AUTO_FIXED));
        assertTrue(diffRows.stream().anyMatch(d ->
                "PAY_CONFLICT".equals(d.getPayNo())
                        && ReconcileDiffType.CONFLICT_UNREFUNDED.name().equals(d.getDiffType())
                        && d.getHandleStatus() == ReconcileService.HANDLE_AUTO_FIXED));
        assertTrue(diffRows.stream().anyMatch(d ->
                "PAY_LOCAL_MORE".equals(d.getPayNo())
                        && ReconcileDiffType.LOCAL_MORE.name().equals(d.getDiffType())
                        && d.getHandleStatus() == ReconcileService.HANDLE_MANUAL_INTERVENE));
        assertTrue(diffRows.stream().anyMatch(d ->
                "PAY_AMT_DIFF".equals(d.getPayNo())
                        && ReconcileDiffType.AMOUNT_DIFF.name().equals(d.getDiffType())
                        && d.getHandleStatus() == ReconcileService.HANDLE_MANUAL_INTERVENE));

        // Verify Prometheus metrics recorded (AC-5.5 / AC-E2E.4)
        Counter channelMoreFixed = meterRegistry.find(PaymentMetrics.METRIC_RECONCILE_DIFF_TOTAL)
                .tag("diff_type", "CHANNEL_MORE")
                .tag("handle_status", "AUTO_FIXED")
                .counter();
        assertNotNull(channelMoreFixed);
        assertEquals(2.0, channelMoreFixed.count());
    }

    @Test
    void outboxRelayShouldSendAndMarkDeadAfterMaxRetries() {
        OutboxMessageEntity msgOk = OutboxMessageEntity.builder()
                .id(1L).msgId("MSG_1").topic(MqTopicConstants.TOPIC_PAYMENT_SUCCESS).tag("")
                .payload("{\"payNo\":\"PAY1\"}").traceId("trace-1").retryCount(0).build();
        OutboxMessageEntity msgFail = OutboxMessageEntity.builder()
                .id(2L).msgId("MSG_2").topic(MqTopicConstants.TOPIC_REFUND_SUCCESS).tag("")
                .payload("{\"refundNo\":\"REF1\"}").traceId("trace-2").retryCount(9).build();

        when(outboxMessageMapper.countPending()).thenReturn(2L, 0L);
        when(rocketMQTemplateProvider.getIfAvailable()).thenReturn(rocketMQTemplate);
        when(outboxMessageMapper.selectDuePendingMessages(any(), anyInt())).thenReturn(List.of(msgOk, msgFail));
        when(rocketMQTemplate.syncSend(eq(MqTopicConstants.TOPIC_PAYMENT_SUCCESS), any(Message.class))).thenReturn(null);
        when(rocketMQTemplate.syncSend(eq(MqTopicConstants.TOPIC_REFUND_SUCCESS), any(Message.class)))
                .thenThrow(new RuntimeException("broker timeout"));
        when(outboxMessageMapper.casMarkSent(1L)).thenReturn(1);

        outboxRelayScheduler.relayPendingMessages();

        verify(outboxMessageMapper).casMarkSent(1L);
        verify(outboxMessageMapper).casMarkRetryOrDead(eq(2L), eq(OutboxStatus.DEAD.getCode()), eq(10), any());
        assertEquals(0.0, meterRegistry.get(PaymentMetrics.METRIC_OUTBOX_PENDING_GAUGE).gauge().value());
    }
}
