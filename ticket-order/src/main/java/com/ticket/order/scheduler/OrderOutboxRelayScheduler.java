package com.ticket.order.scheduler;

import com.ticket.order.service.OrderOutboxService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Periodic transactional outbox relay scheduler with exponential backoff and pending-count gauge refresh.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class OrderOutboxRelayScheduler {

    private final OrderOutboxService orderOutboxService;

    @Scheduled(fixedDelayString = "${ticket.order.outbox-poll-interval-ms:3000}")
    public void relayPendingOutboxMessages() {
        try {
            orderOutboxService.dispatchPendingOutbox();
        } catch (Exception ex) {
            log.error("Outbox relay poll encountered unexpected error", ex);
        }
    }
}
