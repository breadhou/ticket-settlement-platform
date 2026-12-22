package com.ticket.payment.service;

import com.ticket.common.api.client.OrderQueryFeignClient;
import com.ticket.common.api.dto.OrderSnapshotDTO;
import com.ticket.common.core.enums.OrderStatus;
import com.ticket.common.core.enums.PaymentStatus;
import com.ticket.common.core.exception.BizException;
import com.ticket.common.core.exception.ErrorCode;
import com.ticket.common.core.id.SnowflakeIdGenerator;
import com.ticket.common.core.money.MoneyUtils;
import com.ticket.common.core.result.Result;
import com.ticket.common.mq.constants.MqTopicConstants;
import com.ticket.common.mq.event.OrderClosedEvent;
import com.ticket.payment.dto.CreatePaymentRequest;
import com.ticket.payment.dto.PaymentCreateResponse;
import com.ticket.payment.entity.MqConsumeLogEntity;
import com.ticket.payment.entity.PaymentOrderEntity;
import com.ticket.payment.mapper.MqConsumeLogMapper;
import com.ticket.payment.mapper.PaymentOrderMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.util.Objects;

/**
 * Cashier payment order creation (AC-5.1) and order-closed payment cancellation (AC-5.4).
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PaymentService {

    public static final String DEFAULT_CHANNEL = "MOCK_PAY";

    private final OrderQueryFeignClient orderQueryFeignClient;
    private final PaymentOrderMapper paymentOrderMapper;
    private final MqConsumeLogMapper mqConsumeLogMapper;
    private final SnowflakeIdGenerator snowflakeIdGenerator;

    /**
     * Verifies order ownership, UNPAID status, and non-expiration via OrderQueryFeignClient,
     * then idempotently creates or returns an existing PAY_INIT payment order.
     */
    @Transactional(rollbackFor = Exception.class)
    public PaymentCreateResponse createPayment(Long currentUserId, CreatePaymentRequest request) {
        if (currentUserId == null || currentUserId <= 0L) {
            throw new BizException(ErrorCode.UNAUTHORIZED, "无效的用户身份 X-User-Id");
        }
        String orderNo = request.getOrderNo().trim();

        Result<OrderSnapshotDTO> orderResult = orderQueryFeignClient.getOrderSnapshot(orderNo);
        if (orderResult == null) {
            throw new BizException(ErrorCode.SERVICE_UNAVAILABLE, "查询订单服务无响应: orderNo=" + orderNo);
        }
        if (!orderResult.isSuccess() || orderResult.getData() == null) {
            if (orderResult.getCode() == ErrorCode.ORDER_NOT_FOUND.getCode()) {
                throw new BizException(ErrorCode.ORDER_NOT_FOUND, "订单不存在: " + orderNo);
            }
            throw new BizException(ErrorCode.SERVICE_UNAVAILABLE,
                    "查询订单快照失败: code=" + orderResult.getCode() + ", msg=" + orderResult.getMessage());
        }

        OrderSnapshotDTO order = orderResult.getData();
        if (!Objects.equals(order.getUserId(), currentUserId)) {
            throw new BizException(ErrorCode.FORBIDDEN, "无权为其他用户的订单发起支付");
        }
        if (!Objects.equals(order.getStatus(), OrderStatus.UNPAID.getCode())) {
            throw new BizException(ErrorCode.ORDER_STATUS_ILLEGAL,
                    "订单非待支付状态，无法创建支付单: status=" + order.getStatus());
        }
        if (order.getExpireTime() != null && order.getExpireTime().isBefore(LocalDateTime.now())) {
            throw new BizException(ErrorCode.ORDER_STATUS_ILLEGAL, "订单已超过支付有效期");
        }
        if (order.getTotalAmountFen() == null || order.getTotalAmountFen() <= 0L) {
            throw new BizException(ErrorCode.BAD_REQUEST, "订单金额非法");
        }
        MoneyUtils.assertPositive(order.getTotalAmountFen(), "order.totalAmountFen");

        // Idempotent lookup by orderNo
        PaymentOrderEntity existing = paymentOrderMapper.selectByOrderNo(orderNo);
        if (existing != null) {
            if (existing.getStatus() == PaymentStatus.PAY_INIT.getCode()) {
                return toCreateResponse(existing);
            }
            throw new BizException(ErrorCode.PAYMENT_STATUS_ILLEGAL,
                    "该订单已存在非待支付状态的支付单: payNo=" + existing.getPayNo() + ", status=" + existing.getStatus());
        }

        String channel = StringUtils.hasText(request.getChannel()) ? request.getChannel().trim() : DEFAULT_CHANNEL;
        LocalDateTime now = LocalDateTime.now();
        PaymentOrderEntity created = PaymentOrderEntity.builder()
                .payNo(snowflakeIdGenerator.nextIdWithPrefix("PAY"))
                .orderNo(orderNo)
                .userId(order.getUserId())
                .amountFen(order.getTotalAmountFen())
                .channel(channel)
                .status(PaymentStatus.PAY_INIT.getCode())
                .version(0)
                .createdAt(now)
                .updatedAt(now)
                .build();

        try {
            paymentOrderMapper.insert(created);
            log.info("Created payment order: payNo={}, orderNo={}, userId={}, amountFen={}, channel={}",
                    created.getPayNo(), orderNo, currentUserId, created.getAmountFen(), channel);
            return toCreateResponse(created);
        } catch (DuplicateKeyException ex) {
            log.info("Concurrent payment create hit uk_order_no, returning existing: orderNo={}", orderNo);
            PaymentOrderEntity concurrent = paymentOrderMapper.selectByOrderNo(orderNo);
            if (concurrent == null) {
                throw new BizException(ErrorCode.INTERNAL_ERROR, "并发创建支付单冲突回查失败: orderNo=" + orderNo, ex);
            }
            if (concurrent.getStatus() != PaymentStatus.PAY_INIT.getCode()) {
                throw new BizException(ErrorCode.PAYMENT_STATUS_ILLEGAL,
                        "支付单状态已推进: payNo=" + concurrent.getPayNo() + ", status=" + concurrent.getStatus());
            }
            return toCreateResponse(concurrent);
        }
    }

    /**
     * Handles TOPIC_ORDER_CLOSED by idempotently closing PAY_INIT(10) -> PAY_CLOSED(30).
     */
    @Transactional(rollbackFor = Exception.class)
    public void handleOrderClosedEvent(OrderClosedEvent event, String brokerMsgId) {
        if (event == null || !StringUtils.hasText(event.getOrderNo())) {
            log.warn("Ignoring invalid OrderClosedEvent: {}", event);
            return;
        }
        String idempotentKey = "ORDER_CLOSED:" + event.getOrderNo();
        MqConsumeLogEntity consumeLog = MqConsumeLogEntity.builder()
                .consumerGroup(MqTopicConstants.CG_PAYMENT_ORDER_CLOSED)
                .idempotentKey(idempotentKey)
                .msgId(StringUtils.hasText(brokerMsgId) ? brokerMsgId : idempotentKey)
                .consumeStatus(1)
                .createdAt(LocalDateTime.now())
                .build();
        try {
            mqConsumeLogMapper.insert(consumeLog);
        } catch (DuplicateKeyException ex) {
            log.info("Duplicate TOPIC_ORDER_CLOSED ignored idempotently: orderNo={}", event.getOrderNo());
            return;
        }

        PaymentOrderEntity paymentOrder = paymentOrderMapper.selectByOrderNo(event.getOrderNo());
        if (paymentOrder == null) {
            log.info("No payment order exists for closed orderNo={}, nothing to close", event.getOrderNo());
            return;
        }

        if (paymentOrder.getStatus() == PaymentStatus.PAY_INIT.getCode()) {
            PaymentStatus.PAY_INIT.assertCanTransitionTo(PaymentStatus.PAY_CLOSED);
            int rows = paymentOrderMapper.casUpdateStatus(
                    paymentOrder.getPayNo(),
                    PaymentStatus.PAY_INIT.getCode(),
                    PaymentStatus.PAY_CLOSED.getCode());
            log.info("Closed payment order on TOPIC_ORDER_CLOSED: payNo={}, orderNo={}, affectedRows={}",
                    paymentOrder.getPayNo(), event.getOrderNo(), rows);
        } else {
            log.info("Payment order already beyond PAY_INIT on TOPIC_ORDER_CLOSED, skipping close: payNo={}, status={}",
                    paymentOrder.getPayNo(), paymentOrder.getStatus());
        }
    }

    private PaymentCreateResponse toCreateResponse(PaymentOrderEntity entity) {
        return PaymentCreateResponse.builder()
                .payNo(entity.getPayNo())
                .orderNo(entity.getOrderNo())
                .amountFen(entity.getAmountFen())
                .status(entity.getStatus())
                .channel(entity.getChannel())
                .build();
    }
}
