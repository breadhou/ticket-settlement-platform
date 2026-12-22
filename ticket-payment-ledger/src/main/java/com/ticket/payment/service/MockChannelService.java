package com.ticket.payment.service;

import com.ticket.common.core.exception.BizException;
import com.ticket.common.core.exception.ErrorCode;
import com.ticket.common.core.id.SnowflakeIdGenerator;
import com.ticket.common.core.money.MoneyUtils;
import com.ticket.common.core.trace.MdcTaskDecorator;
import com.ticket.payment.config.PaymentProperties;
import com.ticket.payment.dto.MockChannelPayRequest;
import com.ticket.payment.dto.MockChannelPayResponse;
import com.ticket.payment.dto.PaymentCallbackRequest;
import com.ticket.payment.entity.MockChannelBillEntity;
import com.ticket.payment.entity.PaymentOrderEntity;
import com.ticket.payment.mapper.MockChannelBillMapper;
import com.ticket.payment.mapper.PaymentOrderMapper;
import com.ticket.payment.util.HmacSignatureUtils;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.concurrent.Executor;

/**
 * Fault-injectable simulated third-party payment channel (AC-5.2).
 * Supports delaySeconds, repeatCount, dropCallback, and custom channelTradeNo (100% compatible with chaos_drills.ps1).
 */
@Slf4j
@Service
public class MockChannelService {

    private final PaymentOrderMapper paymentOrderMapper;
    private final MockChannelBillMapper mockChannelBillMapper;
    private final PaymentCallbackService paymentCallbackService;
    private final SnowflakeIdGenerator snowflakeIdGenerator;
    private final PaymentProperties paymentProperties;
    private final MdcTaskDecorator mdcTaskDecorator;
    private final Executor mockCallbackExecutor;
    private final TaskScheduler mockCallbackScheduler;

    public MockChannelService(
            PaymentOrderMapper paymentOrderMapper,
            MockChannelBillMapper mockChannelBillMapper,
            PaymentCallbackService paymentCallbackService,
            SnowflakeIdGenerator snowflakeIdGenerator,
            PaymentProperties paymentProperties,
            MdcTaskDecorator mdcTaskDecorator,
            @Qualifier("mockCallbackExecutor") Executor mockCallbackExecutor,
            @Qualifier("mockCallbackScheduler") TaskScheduler mockCallbackScheduler) {
        this.paymentOrderMapper = paymentOrderMapper;
        this.mockChannelBillMapper = mockChannelBillMapper;
        this.paymentCallbackService = paymentCallbackService;
        this.snowflakeIdGenerator = snowflakeIdGenerator;
        this.paymentProperties = paymentProperties;
        this.mdcTaskDecorator = mdcTaskDecorator;
        this.mockCallbackExecutor = mockCallbackExecutor;
        this.mockCallbackScheduler = mockCallbackScheduler;
    }

    public MockChannelPayResponse simulatePay(MockChannelPayRequest request) {
        String payNo = request.getPayNo().trim();
        PaymentOrderEntity localPayment = paymentOrderMapper.selectByPayNo(payNo);

        String orderNo = StringUtils.hasText(request.getOrderNo())
                ? request.getOrderNo().trim()
                : (localPayment != null ? localPayment.getOrderNo() : null);
        Long amountFen = request.getAmountFen() != null
                ? request.getAmountFen()
                : (localPayment != null ? localPayment.getAmountFen() : null);

        if (!StringUtils.hasText(orderNo)) {
            throw new BizException(ErrorCode.PAYMENT_NOT_FOUND,
                    "未传 orderNo 且本地未找到对应支付单: payNo=" + payNo);
        }
        if (amountFen == null || amountFen <= 0L) {
            throw new BizException(ErrorCode.BAD_REQUEST, "支付金额必须大于 0 分");
        }
        MoneyUtils.assertPositive(amountFen, "amountFen");

        String channelTradeNo = StringUtils.hasText(request.getChannelTradeNo())
                ? request.getChannelTradeNo().trim()
                : snowflakeIdGenerator.nextIdWithPrefix("CH");
        int delaySeconds = request.getDelaySeconds() != null ? Math.max(0, request.getDelaySeconds()) : 0;
        int repeatCount = request.getRepeatCount() != null ? Math.max(1, request.getRepeatCount()) : 1;
        boolean dropCallback = Boolean.TRUE.equals(request.getDropCallback());

        // 1. Idempotently write real third-party channel PAY bill
        persistChannelPayBillIdempotently(channelTradeNo, payNo, amountFen);

        // 2. If dropCallback == true, persist channel bill ONLY and drop callback (Drill 3)
        if (dropCallback) {
            log.warn("Mock channel injected DROP_CALLBACK fault: payNo={}, orderNo={}, channelTradeNo={}, amountFen={}",
                    payNo, orderNo, channelTradeNo, amountFen);
            return MockChannelPayResponse.builder()
                    .channelTradeNo(channelTradeNo)
                    .payNo(payNo)
                    .scheduledCallbacks(0)
                    .dropCallback(true)
                    .build();
        }

        // 3. Schedule signed callback(s) respecting delaySeconds & repeatCount with MDC propagation
        Runnable dispatchBurst = mdcTaskDecorator.decorate(() -> {
            for (int i = 0; i < repeatCount; i++) {
                final int seq = i + 1;
                Runnable singleCallback = mdcTaskDecorator.decorate(
                        () -> dispatchSignedCallback(payNo, orderNo, channelTradeNo, amountFen, seq, repeatCount));
                mockCallbackExecutor.execute(singleCallback);
            }
        });

        if (delaySeconds > 0) {
            log.info("Mock channel scheduled delayed callback: payNo={}, channelTradeNo={}, delaySeconds={}, repeatCount={}",
                    payNo, channelTradeNo, delaySeconds, repeatCount);
            mockCallbackScheduler.schedule(dispatchBurst, Instant.now().plusSeconds(delaySeconds));
        } else {
            log.info("Mock channel dispatching immediate callback(s): payNo={}, channelTradeNo={}, repeatCount={}",
                    payNo, channelTradeNo, repeatCount);
            dispatchBurst.run();
        }

        return MockChannelPayResponse.builder()
                .channelTradeNo(channelTradeNo)
                .payNo(payNo)
                .scheduledCallbacks(repeatCount)
                .dropCallback(false)
                .build();
    }

    private void persistChannelPayBillIdempotently(String channelTradeNo, String payNo, long amountFen) {
        if (mockChannelBillMapper.selectByChannelTradeNo(channelTradeNo) != null) {
            return;
        }
        LocalDateTime now = LocalDateTime.now();
        MockChannelBillEntity bill = MockChannelBillEntity.builder()
                .channelTradeNo(channelTradeNo)
                .mchBizNo(payNo)
                .billType(DoubleEntryLedgerService.BIZ_TYPE_PAY)
                .amountFen(amountFen)
                .billDate(LocalDate.now())
                .tradeTime(now)
                .build();
        try {
            mockChannelBillMapper.insert(bill);
            log.info("Persisted mock channel PAY bill: channelTradeNo={}, payNo={}, amountFen={}",
                    channelTradeNo, payNo, amountFen);
        } catch (DuplicateKeyException ex) {
            log.info("Idempotent skip for existing mock channel PAY bill: channelTradeNo={}", channelTradeNo);
        }
    }

    private void dispatchSignedCallback(
            String payNo,
            String orderNo,
            String channelTradeNo,
            long amountFen,
            int seq,
            int total) {
        long timestamp = System.currentTimeMillis();
        String signature = HmacSignatureUtils.sign(
                payNo, orderNo, channelTradeNo, amountFen, timestamp, paymentProperties.getMockChannelSecret());
        PaymentCallbackRequest cbRequest = PaymentCallbackRequest.builder()
                .payNo(payNo)
                .orderNo(orderNo)
                .channelTradeNo(channelTradeNo)
                .amountFen(amountFen)
                .timestamp(timestamp)
                .signature(signature)
                .build();
        try {
            String ack = paymentCallbackService.handleCallback(cbRequest);
            log.debug("Mock channel callback {}/{} completed: payNo={}, ack={}", seq, total, payNo, ack);
        } catch (Exception ex) {
            log.error("Mock channel callback {}/{} failed: payNo={}, err={}", seq, total, payNo, ex.getMessage(), ex);
        }
    }
}
