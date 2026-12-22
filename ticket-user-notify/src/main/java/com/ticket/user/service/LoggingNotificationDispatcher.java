package com.ticket.user.service;

import com.ticket.common.mq.event.OrderIssuedEvent;
import com.ticket.common.mq.event.RefundSuccessEvent;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * Default logging implementation simulating SMS / Push notification delivery.
 */
@Slf4j
@Component
public class LoggingNotificationDispatcher implements NotificationDispatcher {

    @Override
    public void sendOrderIssuedNotification(OrderIssuedEvent event) {
        log.info("[NOTIFY-ORDER-ISSUED] userId={}, orderNo={}, eventId={}, ticketCount={}, ticketCodes={}",
                event.getUserId(), event.getOrderNo(), event.getEventId(),
                event.getTicketCount(), event.getTicketCodes());
    }

    @Override
    public void sendRefundSuccessNotification(RefundSuccessEvent event) {
        log.info("[NOTIFY-REFUND-SUCCESS] userId={}, orderNo={}, refundNo={}, amountFen={}, reason={}",
                event.getUserId(), event.getOrderNo(), event.getRefundNo(),
                event.getRefundAmountFen(), event.getRefundReason());
    }
}
