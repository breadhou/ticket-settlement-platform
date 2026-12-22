package com.ticket.user.service;

import com.ticket.common.mq.event.OrderIssuedEvent;
import com.ticket.common.mq.event.RefundSuccessEvent;

/**
 * Abstraction for dispatching outbound ticket-issued and refund-success user notifications (SMS / App Push).
 */
public interface NotificationDispatcher {

    void sendOrderIssuedNotification(OrderIssuedEvent event);

    void sendRefundSuccessNotification(RefundSuccessEvent event);
}
