package com.ticket.payment;

import com.ticket.common.api.client.OrderQueryFeignClient;
import com.ticket.common.api.dto.OrderSnapshotDTO;
import com.ticket.common.core.enums.OrderStatus;
import com.ticket.common.core.enums.PaymentStatus;
import com.ticket.common.core.exception.BizException;
import com.ticket.common.core.exception.ErrorCode;
import com.ticket.common.core.id.SnowflakeIdGenerator;
import com.ticket.common.core.result.Result;
import com.ticket.common.mq.event.OrderClosedEvent;
import com.ticket.payment.dto.CreatePaymentRequest;
import com.ticket.payment.dto.PaymentCreateResponse;
import com.ticket.payment.entity.MqConsumeLogEntity;
import com.ticket.payment.entity.PaymentOrderEntity;
import com.ticket.payment.mapper.MqConsumeLogMapper;
import com.ticket.payment.mapper.PaymentOrderMapper;
import com.ticket.payment.service.PaymentService;
import com.ticket.payment.util.HmacSignatureUtils;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DuplicateKeyException;

import java.time.LocalDateTime;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * Unit tests for HMAC-SHA256 signing/verification, cashier payment creation (AC-5.1),
 * and TOPIC_ORDER_CLOSED payment closing (AC-5.4).
 */
@ExtendWith(MockitoExtension.class)
class HmacAndCashierPaymentTest {

    private static final String SECRET = "mock-pay-channel-hmac-secret-2026";

    @Mock
    private OrderQueryFeignClient orderQueryFeignClient;
    @Mock
    private PaymentOrderMapper paymentOrderMapper;
    @Mock
    private MqConsumeLogMapper mqConsumeLogMapper;

    private PaymentService paymentService;

    @BeforeEach
    void setUp() {
        SnowflakeIdGenerator snowflake = new SnowflakeIdGenerator(1, 4);
        paymentService = new PaymentService(orderQueryFeignClient, paymentOrderMapper, mqConsumeLogMapper, snowflake);
    }

    @Test
    void hmacSignatureShouldVerifyValidAndRejectTampered() {
        long ts = 1734567890123L;
        String sig = HmacSignatureUtils.sign("PAY1001", "ORD1001", "CH1001", 76000L, ts, SECRET);

        assertNotNull(sig);
        assertEquals(64, sig.length());
        assertTrue(HmacSignatureUtils.verify("PAY1001", "ORD1001", "CH1001", 76000L, ts, sig, SECRET));

        // Amount tampered
        assertFalse(HmacSignatureUtils.verify("PAY1001", "ORD1001", "CH1001", 100L, ts, sig, SECRET));
        // Wrong secret
        assertFalse(HmacSignatureUtils.verify("PAY1001", "ORD1001", "CH1001", 76000L, ts, sig, "wrong-secret"));
        // Blank signature
        assertFalse(HmacSignatureUtils.verify("PAY1001", "ORD1001", "CH1001", 76000L, ts, "", SECRET));
    }

    @Test
    void createPaymentShouldSucceedAndCreatePayInitOrder() {
        OrderSnapshotDTO snapshot = OrderSnapshotDTO.builder()
                .orderNo("ORD1001")
                .userId(10001L)
                .totalAmountFen(76000L)
                .status(OrderStatus.UNPAID.getCode())
                .expireTime(LocalDateTime.now().plusMinutes(10))
                .build();
        when(orderQueryFeignClient.getOrderSnapshot("ORD1001")).thenReturn(Result.ok(snapshot));
        when(paymentOrderMapper.selectByOrderNo("ORD1001")).thenReturn(null);
        when(paymentOrderMapper.insert(any(PaymentOrderEntity.class))).thenReturn(1);

        PaymentCreateResponse resp = paymentService.createPayment(
                10001L, CreatePaymentRequest.builder().orderNo("ORD1001").channel("MOCK_PAY").build());

        assertTrue(resp.getPayNo().startsWith("PAY"));
        assertEquals("ORD1001", resp.getOrderNo());
        assertEquals(76000L, resp.getAmountFen());
        assertEquals(PaymentStatus.PAY_INIT.getCode(), resp.getStatus());
        assertEquals("MOCK_PAY", resp.getChannel());

        ArgumentCaptor<PaymentOrderEntity> captor = ArgumentCaptor.forClass(PaymentOrderEntity.class);
        verify(paymentOrderMapper).insert(captor.capture());
        assertEquals(PaymentStatus.PAY_INIT.getCode(), captor.getValue().getStatus());
        assertEquals(76000L, captor.getValue().getAmountFen());
    }

    @Test
    void createPaymentShouldReturnExistingIdempotently() {
        OrderSnapshotDTO snapshot = OrderSnapshotDTO.builder()
                .orderNo("ORD1002")
                .userId(10001L)
                .totalAmountFen(38000L)
                .status(OrderStatus.UNPAID.getCode())
                .expireTime(LocalDateTime.now().plusMinutes(10))
                .build();
        PaymentOrderEntity existing = PaymentOrderEntity.builder()
                .payNo("PAY999")
                .orderNo("ORD1002")
                .userId(10001L)
                .amountFen(38000L)
                .channel("MOCK_PAY")
                .status(PaymentStatus.PAY_INIT.getCode())
                .build();

        when(orderQueryFeignClient.getOrderSnapshot("ORD1002")).thenReturn(Result.ok(snapshot));
        when(paymentOrderMapper.selectByOrderNo("ORD1002")).thenReturn(existing);

        PaymentCreateResponse resp = paymentService.createPayment(
                10001L, CreatePaymentRequest.builder().orderNo("ORD1002").build());

        assertEquals("PAY999", resp.getPayNo());
        verify(paymentOrderMapper, never()).insert(any(PaymentOrderEntity.class));
    }

    @Test
    void createPaymentShouldRejectOtherUserOrClosedOrExpiredOrder() {
        OrderSnapshotDTO otherUserOrder = OrderSnapshotDTO.builder()
                .orderNo("ORD1003")
                .userId(20002L)
                .totalAmountFen(38000L)
                .status(OrderStatus.UNPAID.getCode())
                .expireTime(LocalDateTime.now().plusMinutes(10))
                .build();
        when(orderQueryFeignClient.getOrderSnapshot("ORD1003")).thenReturn(Result.ok(otherUserOrder));

        BizException forbidden = assertThrows(BizException.class, () ->
                paymentService.createPayment(10001L, CreatePaymentRequest.builder().orderNo("ORD1003").build()));
        assertEquals(ErrorCode.FORBIDDEN, forbidden.getErrorCode());

        OrderSnapshotDTO expiredOrder = OrderSnapshotDTO.builder()
                .orderNo("ORD1004")
                .userId(10001L)
                .totalAmountFen(38000L)
                .status(OrderStatus.UNPAID.getCode())
                .expireTime(LocalDateTime.now().minusSeconds(10))
                .build();
        when(orderQueryFeignClient.getOrderSnapshot("ORD1004")).thenReturn(Result.ok(expiredOrder));

        BizException expiredEx = assertThrows(BizException.class, () ->
                paymentService.createPayment(10001L, CreatePaymentRequest.builder().orderNo("ORD1004").build()));
        assertEquals(ErrorCode.ORDER_STATUS_ILLEGAL, expiredEx.getErrorCode());

        OrderSnapshotDTO closedOrder = OrderSnapshotDTO.builder()
                .orderNo("ORD1005")
                .userId(10001L)
                .totalAmountFen(38000L)
                .status(OrderStatus.CLOSED.getCode())
                .expireTime(LocalDateTime.now().plusMinutes(5))
                .build();
        when(orderQueryFeignClient.getOrderSnapshot("ORD1005")).thenReturn(Result.ok(closedOrder));

        BizException closedEx = assertThrows(BizException.class, () ->
                paymentService.createPayment(10001L, CreatePaymentRequest.builder().orderNo("ORD1005").build()));
        assertEquals(ErrorCode.ORDER_STATUS_ILLEGAL, closedEx.getErrorCode());
    }

    @Test
    void handleOrderClosedShouldCasClosePayInitAndIgnoreDuplicates() {
        OrderClosedEvent event = OrderClosedEvent.builder()
                .orderNo("ORD2001")
                .userId(10001L)
                .closeReason("TIMEOUT_CLOSE")
                .traceId("trace-close-1")
                .build();
        PaymentOrderEntity payInit = PaymentOrderEntity.builder()
                .payNo("PAY2001")
                .orderNo("ORD2001")
                .status(PaymentStatus.PAY_INIT.getCode())
                .build();

        when(mqConsumeLogMapper.insert(any(MqConsumeLogEntity.class)))
                .thenReturn(1)
                .thenThrow(new DuplicateKeyException("uk_group_idem"));
        when(paymentOrderMapper.selectByOrderNo("ORD2001")).thenReturn(payInit);
        when(paymentOrderMapper.casUpdateStatus("PAY2001", 10, 30)).thenReturn(1);

        // First delivery closes payment
        paymentService.handleOrderClosedEvent(event, "BROKER-MSG-1");
        verify(paymentOrderMapper, times(1)).casUpdateStatus("PAY2001", 10, 30);

        // Second delivery skipped idempotently by t_mq_consume_log
        paymentService.handleOrderClosedEvent(event, "BROKER-MSG-2");
        verify(paymentOrderMapper, times(1)).casUpdateStatus("PAY2001", 10, 30);
    }
}
