package com.ticket.payment;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ticket.common.core.enums.PaymentStatus;
import com.ticket.common.core.enums.RefundReason;
import com.ticket.common.core.enums.RefundStatus;
import com.ticket.common.core.exception.BizException;
import com.ticket.common.core.exception.ErrorCode;
import com.ticket.common.core.id.SnowflakeIdGenerator;
import com.ticket.common.mq.constants.MqTopicConstants;
import com.ticket.common.mq.event.AutoRefundEvent;
import com.ticket.common.mq.event.RefundSuccessEvent;
import com.ticket.payment.config.PaymentProperties;
import com.ticket.payment.dto.PaymentCallbackRequest;
import com.ticket.payment.entity.LedgerEntryEntity;
import com.ticket.payment.entity.MockChannelBillEntity;
import com.ticket.payment.entity.MqConsumeLogEntity;
import com.ticket.payment.entity.OutboxMessageEntity;
import com.ticket.payment.entity.PaymentOrderEntity;
import com.ticket.payment.entity.RefundOrderEntity;
import com.ticket.payment.mapper.LedgerEntryMapper;
import com.ticket.payment.mapper.MockChannelBillMapper;
import com.ticket.payment.mapper.MqConsumeLogMapper;
import com.ticket.payment.mapper.OutboxMessageMapper;
import com.ticket.payment.mapper.PaymentOrderMapper;
import com.ticket.payment.mapper.RefundOrderMapper;
import com.ticket.payment.metrics.PaymentMetrics;
import com.ticket.payment.service.DoubleEntryLedgerService;
import com.ticket.payment.service.OutboxService;
import com.ticket.payment.service.PaymentCallbackService;
import com.ticket.payment.service.RefundService;
import com.ticket.payment.util.HmacSignatureUtils;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DuplicateKeyException;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * Verifies AC-5.3, AC-5.4, Drill 1 (10-thread concurrent duplicate callbacks),
 * and Drill 2 (PAY_CLOSED unilateral reversal + TOPIC_AUTO_REFUND 4-entry zero-net-escrow accounting).
 */
@ExtendWith(MockitoExtension.class)
class PaymentCallbackAndChaosDrillsTest {

    private static final String SECRET = "mock-pay-channel-hmac-secret-2026";

    @Mock
    private PaymentOrderMapper paymentOrderMapper;
    @Mock
    private RefundOrderMapper refundOrderMapper;
    @Mock
    private LedgerEntryMapper ledgerEntryMapper;
    @Mock
    private MockChannelBillMapper mockChannelBillMapper;
    @Mock
    private OutboxMessageMapper outboxMessageMapper;
    @Mock
    private MqConsumeLogMapper mqConsumeLogMapper;

    private PaymentProperties paymentProperties;
    private ObjectMapper objectMapper;
    private DoubleEntryLedgerService doubleEntryLedgerService;
    private OutboxService outboxService;
    private RefundService refundService;
    private PaymentCallbackService paymentCallbackService;

    @BeforeEach
    void setUp() {
        paymentProperties = new PaymentProperties();
        paymentProperties.setMockChannelSecret(SECRET);
        objectMapper = new ObjectMapper();
        SnowflakeIdGenerator snowflake = new SnowflakeIdGenerator(1, 4);
        PaymentMetrics metrics = new PaymentMetrics(new SimpleMeterRegistry());

        doubleEntryLedgerService = new DoubleEntryLedgerService(ledgerEntryMapper, snowflake);
        outboxService = new OutboxService(outboxMessageMapper, snowflake, objectMapper, metrics);
        refundService = new RefundService(
                paymentOrderMapper, refundOrderMapper, mockChannelBillMapper, mqConsumeLogMapper,
                doubleEntryLedgerService, outboxService, snowflake, metrics);
        paymentCallbackService = new PaymentCallbackService(
                paymentProperties, paymentOrderMapper, doubleEntryLedgerService, outboxService, refundService);
    }

    @Test
    void callbackShouldRejectInvalidSignatureAndAmountMismatch() {
        long ts = System.currentTimeMillis();
        PaymentCallbackRequest badSigReq = PaymentCallbackRequest.builder()
                .payNo("PAY_BAD_1")
                .orderNo("ORD_BAD_1")
                .channelTradeNo("CH_BAD_1")
                .amountFen(38000L)
                .timestamp(ts)
                .signature("deadbeef")
                .build();

        BizException signEx = assertThrows(BizException.class, () -> paymentCallbackService.handleCallback(badSigReq));
        assertEquals(ErrorCode.PAYMENT_SIGN_INVALID, signEx.getErrorCode());
        assertEquals(40002, signEx.getCode());

        // Valid signature but tampered amount vs DB
        long tamperedAmount = 100L;
        String validSigForTampered = HmacSignatureUtils.sign("PAY_BAD_2", "ORD_BAD_2", "CH_BAD_2", tamperedAmount, ts, SECRET);
        PaymentCallbackRequest amountMismatchReq = PaymentCallbackRequest.builder()
                .payNo("PAY_BAD_2")
                .orderNo("ORD_BAD_2")
                .channelTradeNo("CH_BAD_2")
                .amountFen(tamperedAmount)
                .timestamp(ts)
                .signature(validSigForTampered)
                .build();

        when(paymentOrderMapper.selectByPayNo("PAY_BAD_2")).thenReturn(PaymentOrderEntity.builder()
                .payNo("PAY_BAD_2")
                .orderNo("ORD_BAD_2")
                .userId(10001L)
                .amountFen(76000L)
                .status(PaymentStatus.PAY_INIT.getCode())
                .build());

        BizException amtEx = assertThrows(BizException.class, () -> paymentCallbackService.handleCallback(amountMismatchReq));
        assertEquals(ErrorCode.PAYMENT_AMOUNT_MISMATCH, amtEx.getErrorCode());
        assertEquals(40003, amtEx.getCode());
    }

    /**
     * Drill 1 (AC-E2E.1): 10 concurrent threads firing duplicate signed callbacks simultaneously.
     * Exactly 1 thread wins SQL CAS (PAY_INIT -> PAY_SUCCESS), inserting 1 balanced DEBIT/CREDIT pair (2 rows)
     * and 1 TOPIC_PAYMENT_SUCCESS outbox message; all 10 threads return "SUCCESS".
     */
    @Test
    void drill1TenConcurrentDuplicateCallbacksShouldProduceExactlyOneLedgerPairAndOneOutbox() throws Exception {
        String payNo = "PAY_DRILL1_001";
        String orderNo = "ORD_DRILL1_001";
        String channelTradeNo = "CH_DUP_" + payNo;
        long amountFen = 76000L;

        AtomicInteger dbStatus = new AtomicInteger(PaymentStatus.PAY_INIT.getCode());
        AtomicInteger dbVersion = new AtomicInteger(0);
        List<LedgerEntryEntity> ledgerRows = Collections.synchronizedList(new ArrayList<>());
        List<OutboxMessageEntity> outboxRows = Collections.synchronizedList(new ArrayList<>());

        when(paymentOrderMapper.selectByPayNo(payNo)).thenAnswer(inv -> PaymentOrderEntity.builder()
                .payNo(payNo)
                .orderNo(orderNo)
                .userId(10001L)
                .amountFen(amountFen)
                .status(dbStatus.get())
                .version(dbVersion.get())
                .build());

        when(paymentOrderMapper.casMarkPaid(eq(payNo), eq(10), eq(20), eq(channelTradeNo), any(LocalDateTime.class)))
                .thenAnswer(inv -> {
                    if (dbStatus.compareAndSet(10, 20)) {
                        dbVersion.incrementAndGet();
                        return 1;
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

        int threadCount = 10;
        ExecutorService pool = Executors.newFixedThreadPool(threadCount);
        CountDownLatch ready = new CountDownLatch(threadCount);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<String>> futures = new ArrayList<>();

        for (int i = 0; i < threadCount; i++) {
            futures.add(pool.submit(() -> {
                long ts = System.currentTimeMillis();
                String sig = HmacSignatureUtils.sign(payNo, orderNo, channelTradeNo, amountFen, ts, SECRET);
                PaymentCallbackRequest req = PaymentCallbackRequest.builder()
                        .payNo(payNo)
                        .orderNo(orderNo)
                        .channelTradeNo(channelTradeNo)
                        .amountFen(amountFen)
                        .timestamp(ts)
                        .signature(sig)
                        .build();
                ready.countDown();
                start.await();
                return paymentCallbackService.handleCallback(req);
            }));
        }

        ready.await();
        start.countDown();

        for (Future<String> future : futures) {
            assertEquals("SUCCESS", future.get());
        }
        pool.shutdown();

        // Assertions for AC-E2E.1
        assertEquals(PaymentStatus.PAY_SUCCESS.getCode(), dbStatus.get());
        assertEquals(1, dbVersion.get(), "CAS should succeed exactly once across 10 concurrent threads");
        assertEquals(2, ledgerRows.size(), "Must generate exactly 1 DEBIT + 1 CREDIT pair");
        DoubleEntryLedgerService.assertBalanced(ledgerRows);
        assertEquals(amountFen, DoubleEntryLedgerService.calculateNetEscrowFen(ledgerRows));
        assertEquals(1, outboxRows.size(), "Must emit exactly 1 TOPIC_PAYMENT_SUCCESS outbox message");
        assertEquals(MqTopicConstants.TOPIC_PAYMENT_SUCCESS, outboxRows.get(0).getTopic());
    }

    /**
     * Drill 2a (AC-E2E.2): Delayed payment callback hits an already PAY_CLOSED(30) payment order.
     * MUST NOT transition to PAY_SUCCESS(20); instead transitions PAY_CLOSED(30) -> PAY_REFUNDING(40) -> PAY_REFUNDED(50),
     * records 4 immutable double-entry rows (2 PAY + 2 REFUND) with debit == credit and net escrow == 0,
     * creates t_refund_order(LATE_PAY_CONFLICT -> SUCCESS), and emits TOPIC_REFUND_SUCCESS Outbox.
     */
    @Test
    void drill2aLateCallbackOnPayClosedShouldAutoReverseWithZeroNetEscrowAndEmitRefundSuccess() throws Exception {
        String payNo = "PAY_DRILL2_CLOSED";
        String orderNo = "ORD_DRILL2_CLOSED";
        String channelTradeNo = "CH_LATE_" + payNo;
        long amountFen = 128000L;

        AtomicInteger payStatus = new AtomicInteger(PaymentStatus.PAY_CLOSED.getCode());
        AtomicReference<RefundOrderEntity> refundStore = new AtomicReference<>();
        List<LedgerEntryEntity> ledgerRows = new ArrayList<>();
        List<MockChannelBillEntity> channelBills = new ArrayList<>();
        List<OutboxMessageEntity> outboxRows = new ArrayList<>();

        when(paymentOrderMapper.selectByPayNo(payNo)).thenAnswer(inv -> PaymentOrderEntity.builder()
                .payNo(payNo)
                .orderNo(orderNo)
                .userId(10001L)
                .amountFen(amountFen)
                .status(payStatus.get())
                .build());

        when(paymentOrderMapper.casMarkRefundingWithChannelTradeNo(eq(payNo), eq(30), eq(40), eq(channelTradeNo), any()))
                .thenAnswer(inv -> payStatus.compareAndSet(30, 40) ? 1 : 0);
        when(paymentOrderMapper.casUpdateStatus(eq(payNo), eq(40), eq(50)))
                .thenAnswer(inv -> payStatus.compareAndSet(40, 50) ? 1 : 0);

        when(refundOrderMapper.selectByOrderNo(orderNo)).thenAnswer(inv -> refundStore.get());
        when(refundOrderMapper.insert(any(RefundOrderEntity.class))).thenAnswer(inv -> {
            RefundOrderEntity entity = inv.getArgument(0);
            if (!refundStore.compareAndSet(null, entity)) {
                throw new DuplicateKeyException("uk_order_no");
            }
            return 1;
        });
        when(refundOrderMapper.casUpdateStatus(anyString(), anyInt(), anyInt(), any(), any())).thenAnswer(inv -> {
            int expected = inv.getArgument(1);
            int target = inv.getArgument(2);
            String chRef = inv.getArgument(3);
            LocalDateTime refundedAt = inv.getArgument(4);
            RefundOrderEntity ref = refundStore.get();
            if (ref != null && ref.getStatus() == expected) {
                ref.setStatus(target);
                if (chRef != null) {
                    ref.setChannelRefundNo(chRef);
                }
                if (refundedAt != null) {
                    ref.setRefundedAt(refundedAt);
                }
                return 1;
            }
            return 0;
        });

        when(mockChannelBillMapper.selectByChannelTradeNo(anyString())).thenReturn(null);
        when(mockChannelBillMapper.insert(any(MockChannelBillEntity.class))).thenAnswer(inv -> {
            channelBills.add(inv.getArgument(0));
            return 1;
        });
        when(ledgerEntryMapper.insert(any(LedgerEntryEntity.class))).thenAnswer(inv -> {
            ledgerRows.add(inv.getArgument(0));
            return 1;
        });
        when(outboxMessageMapper.insert(any(OutboxMessageEntity.class))).thenAnswer(inv -> {
            outboxRows.add(inv.getArgument(0));
            return 1;
        });

        long ts = System.currentTimeMillis();
        String sig = HmacSignatureUtils.sign(payNo, orderNo, channelTradeNo, amountFen, ts, SECRET);
        PaymentCallbackRequest lateReq = PaymentCallbackRequest.builder()
                .payNo(payNo)
                .orderNo(orderNo)
                .channelTradeNo(channelTradeNo)
                .amountFen(amountFen)
                .timestamp(ts)
                .signature(sig)
                .build();

        String ack = paymentCallbackService.handleCallback(lateReq);

        assertEquals("SUCCESS", ack);
        // Never touched casMarkPaid (PAY_SUCCESS forbidden!)
        verify(paymentOrderMapper, never()).casMarkPaid(anyString(), anyInt(), eq(20), anyString(), any());
        assertEquals(PaymentStatus.PAY_REFUNDED.getCode(), payStatus.get());

        // Refund order assertions
        assertNotNull(refundStore.get());
        assertEquals(RefundReason.LATE_PAY_CONFLICT.name(), refundStore.get().getRefundReason());
        assertEquals(RefundStatus.SUCCESS.getCode(), refundStore.get().getStatus());
        assertNotNull(refundStore.get().getChannelRefundNo());

        // Channel refund bill recorded
        assertEquals(1, channelBills.size());
        assertEquals("REFUND", channelBills.get(0).getBillType());

        // 4 immutable double-entry ledger rows: debit == credit AND net escrow == 0!
        assertEquals(4, ledgerRows.size());
        DoubleEntryLedgerService.assertBalanced(ledgerRows);
        assertEquals(0L, DoubleEntryLedgerService.calculateNetEscrowFen(ledgerRows));

        // TOPIC_REFUND_SUCCESS emitted (NOT TOPIC_PAYMENT_SUCCESS!)
        assertEquals(1, outboxRows.size());
        assertEquals(MqTopicConstants.TOPIC_REFUND_SUCCESS, outboxRows.get(0).getTopic());
        RefundSuccessEvent emitted = objectMapper.readValue(outboxRows.get(0).getPayload(), RefundSuccessEvent.class);
        assertEquals(orderNo, emitted.getOrderNo());
        assertEquals(RefundReason.LATE_PAY_CONFLICT.name(), emitted.getRefundReason());
        assertEquals(amountFen, emitted.getRefundAmountFen());
    }

    /**
     * Drill 2b (AC-5.4): TOPIC_AUTO_REFUND consumer reverses a PAY_SUCCESS(20) payment to PAY_REFUNDED(50),
     * balancing the 2 original PAY entries with 2 reverse REFUND entries (net escrow == 0),
     * emitting TOPIC_REFUND_SUCCESS, and resisting duplicate MQ delivery.
     */
    @Test
    void drill2bAutoRefundConsumerShouldReversePaySuccessAndResistDuplicateDelivery() throws Exception {
        String payNo = "PAY_DRILL2_AUTO";
        String orderNo = "ORD_DRILL2_AUTO";
        long amountFen = 58000L;

        AtomicInteger payStatus = new AtomicInteger(PaymentStatus.PAY_SUCCESS.getCode());
        AtomicReference<RefundOrderEntity> refundStore = new AtomicReference<>();
        Set<String> consumeLogKeys = ConcurrentHashMap.newKeySet();
        List<LedgerEntryEntity> ledgerRows = new ArrayList<>();
        // Pre-seed the 2 original PAY ledger entries
        ledgerRows.add(LedgerEntryEntity.builder()
                .voucherNo("VCH_ORIG").bizType("PAY").bizNo(payNo).orderNo(orderNo)
                .accountCode("CHANNEL_RECEIVABLE").direction("DEBIT").amountFen(amountFen).build());
        ledgerRows.add(LedgerEntryEntity.builder()
                .voucherNo("VCH_ORIG").bizType("PAY").bizNo(payNo).orderNo(orderNo)
                .accountCode("PLATFORM_ESCROW").direction("CREDIT").amountFen(amountFen).build());
        List<OutboxMessageEntity> outboxRows = new ArrayList<>();

        when(mqConsumeLogMapper.insert(any(MqConsumeLogEntity.class))).thenAnswer(inv -> {
            MqConsumeLogEntity log = inv.getArgument(0);
            String key = log.getConsumerGroup() + "|" + log.getIdempotentKey();
            if (!consumeLogKeys.add(key)) {
                throw new DuplicateKeyException("uk_group_idem");
            }
            return 1;
        });
        when(paymentOrderMapper.selectByPayNo(payNo)).thenAnswer(inv -> PaymentOrderEntity.builder()
                .payNo(payNo).orderNo(orderNo).userId(10001L).amountFen(amountFen).status(payStatus.get()).build());
        when(paymentOrderMapper.casUpdateStatus(eq(payNo), eq(20), eq(40)))
                .thenAnswer(inv -> payStatus.compareAndSet(20, 40) ? 1 : 0);
        when(paymentOrderMapper.casUpdateStatus(eq(payNo), eq(40), eq(50)))
                .thenAnswer(inv -> payStatus.compareAndSet(40, 50) ? 1 : 0);

        when(refundOrderMapper.selectByOrderNo(orderNo)).thenAnswer(inv -> refundStore.get());
        when(refundOrderMapper.insert(any(RefundOrderEntity.class))).thenAnswer(inv -> {
            RefundOrderEntity ref = inv.getArgument(0);
            refundStore.set(ref);
            return 1;
        });
        when(refundOrderMapper.casUpdateStatus(anyString(), anyInt(), anyInt(), any(), any())).thenAnswer(inv -> {
            RefundOrderEntity ref = refundStore.get();
            if (ref != null && ref.getStatus() == (int) inv.getArgument(1)) {
                ref.setStatus(inv.getArgument(2));
                if (inv.getArgument(3) != null) {
                    ref.setChannelRefundNo(inv.getArgument(3));
                }
                return 1;
            }
            return 0;
        });
        when(mockChannelBillMapper.selectByChannelTradeNo(anyString())).thenReturn(null);
        when(mockChannelBillMapper.insert(any(MockChannelBillEntity.class))).thenReturn(1);
        when(ledgerEntryMapper.insert(any(LedgerEntryEntity.class))).thenAnswer(inv -> {
            ledgerRows.add(inv.getArgument(0));
            return 1;
        });
        when(outboxMessageMapper.insert(any(OutboxMessageEntity.class))).thenAnswer(inv -> {
            outboxRows.add(inv.getArgument(0));
            return 1;
        });

        AutoRefundEvent event = AutoRefundEvent.builder()
                .orderNo(orderNo)
                .payNo(payNo)
                .userId(10001L)
                .refundAmountFen(amountFen)
                .refundReason(RefundReason.LATE_PAY_CONFLICT.name())
                .traceId("trace-drill2b")
                .build();

        // First delivery executes refund
        refundService.handleAutoRefundEvent(event, "MQ-1");
        // Duplicate delivery is ignored idempotently
        refundService.handleAutoRefundEvent(event, "MQ-2");

        assertEquals(PaymentStatus.PAY_REFUNDED.getCode(), payStatus.get());
        assertEquals(4, ledgerRows.size());
        DoubleEntryLedgerService.assertBalanced(ledgerRows);
        assertEquals(0L, DoubleEntryLedgerService.calculateNetEscrowFen(ledgerRows));
        assertEquals(1, outboxRows.size());
        assertEquals(MqTopicConstants.TOPIC_REFUND_SUCCESS, outboxRows.get(0).getTopic());
    }
}
