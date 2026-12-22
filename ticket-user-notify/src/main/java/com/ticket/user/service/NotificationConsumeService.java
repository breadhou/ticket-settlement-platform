package com.ticket.user.service;

import com.ticket.common.mq.constants.MqTopicConstants;
import com.ticket.common.mq.event.OrderIssuedEvent;
import com.ticket.common.mq.event.RefundSuccessEvent;
import com.ticket.user.entity.MqConsumeLogEntity;
import com.ticket.user.mapper.MqConsumeLogMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Idempotent MQ notification processor backed by t_mq_consume_log (UNIQUE KEY uk_group_idem).
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class NotificationConsumeService {

    private static final int CONSUME_SUCCESS = 1;

    private final MqConsumeLogMapper consumeLogMapper;
    private final NotificationDispatcher notificationDispatcher;

    @Transactional(rollbackFor = Exception.class)
    public boolean handleOrderIssued(OrderIssuedEvent event, String msgId) {
        if (event == null || event.getOrderNo() == null || event.getOrderNo().isBlank()) {
            log.warn("Ignoring invalid OrderIssuedEvent: {}", event);
            return false;
        }
        String idemKey = "ORDER_ISSUED:" + event.getOrderNo();
        if (!tryClaimConsumeLog(MqTopicConstants.CG_USER_ORDER_ISSUED, idemKey, msgId)) {
            log.info("Duplicate TOPIC_ORDER_ISSUED ignored: idemKey={}, msgId={}", idemKey, msgId);
            return false;
        }
        notificationDispatcher.sendOrderIssuedNotification(event);
        return true;
    }

    @Transactional(rollbackFor = Exception.class)
    public boolean handleRefundSuccess(RefundSuccessEvent event, String msgId) {
        if (event == null) {
            log.warn("Ignoring null RefundSuccessEvent");
            return false;
        }
        String bizNo = (event.getOrderNo() != null && !event.getOrderNo().isBlank())
                ? event.getOrderNo()
                : event.getRefundNo();
        if (bizNo == null || bizNo.isBlank()) {
            log.warn("Ignoring invalid RefundSuccessEvent without orderNo/refundNo: {}", event);
            return false;
        }
        String idemKey = "REFUND_SUCCESS:" + bizNo;
        if (!tryClaimConsumeLog(MqTopicConstants.CG_USER_REFUND_SUCCESS, idemKey, msgId)) {
            log.info("Duplicate TOPIC_REFUND_SUCCESS ignored: idemKey={}, msgId={}", idemKey, msgId);
            return false;
        }
        notificationDispatcher.sendRefundSuccessNotification(event);
        return true;
    }

    private boolean tryClaimConsumeLog(String consumerGroup, String idempotentKey, String msgId) {
        MqConsumeLogEntity record = MqConsumeLogEntity.builder()
                .consumerGroup(consumerGroup)
                .idempotentKey(idempotentKey)
                .msgId(msgId == null ? "" : msgId)
                .consumeStatus(CONSUME_SUCCESS)
                .build();
        try {
            consumeLogMapper.insert(record);
            return true;
        } catch (DuplicateKeyException ex) {
            return false;
        }
    }
}
