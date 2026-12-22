package com.ticket.order.metrics;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.stereotype.Component;

import java.util.concurrent.atomic.AtomicLong;

/**
 * Prometheus business metrics for ticket-order (AC-E2E.4):
 * - ticket_grab_requests_total{result=...}
 * - ticket_bucket_borrow_total{tier_id=...}
 * - ticket_payment_conflict_refund_total
 * - ticket_outbox_pending_gauge
 */
@Component
public class OrderMetrics {

    public static final String METRIC_GRAB_REQUESTS = "ticket_grab_requests_total";
    public static final String METRIC_BUCKET_BORROW = "ticket_bucket_borrow_total";
    public static final String METRIC_PAYMENT_CONFLICT_REFUND = "ticket_payment_conflict_refund_total";
    public static final String METRIC_OUTBOX_PENDING_GAUGE = "ticket_outbox_pending_gauge";

    private final MeterRegistry meterRegistry;
    private final Counter paymentConflictRefundCounter;
    private final AtomicLong outboxPendingCount = new AtomicLong(0L);

    public OrderMetrics(MeterRegistry meterRegistry) {
        this.meterRegistry = meterRegistry;
        this.paymentConflictRefundCounter = Counter.builder(METRIC_PAYMENT_CONFLICT_REFUND)
                .description("Total number of closed/cancelled orders receiving late payment success and routed to auto-refund")
                .register(meterRegistry);
        Gauge.builder(METRIC_OUTBOX_PENDING_GAUGE, outboxPendingCount, AtomicLong::get)
                .description("Current count of pending transactional outbox messages in db_ticket_order")
                .register(meterRegistry);

        // Pre-register standard grab result counters so Prometheus immediately exposes the metric series
        Counter.builder(METRIC_GRAB_REQUESTS).tag("result", "accepted").register(meterRegistry);
        Counter.builder(METRIC_GRAB_REQUESTS).tag("result", "sold_out").register(meterRegistry);
        Counter.builder(METRIC_GRAB_REQUESTS).tag("result", "duplicate").register(meterRegistry);
        Counter.builder(METRIC_GRAB_REQUESTS).tag("result", "limit_exceeded").register(meterRegistry);
        Counter.builder(METRIC_GRAB_REQUESTS).tag("result", "rejected").register(meterRegistry);
    }

    public void recordGrab(String result) {
        Counter.builder(METRIC_GRAB_REQUESTS)
                .description("Total ticket grab requests partitioned by outcome")
                .tag("result", result)
                .register(meterRegistry)
                .increment();
    }

    public void incrementBucketBorrow(long tierId) {
        Counter.builder(METRIC_BUCKET_BORROW)
                .description("Total cross-bucket stock borrow hits during ring probing")
                .tag("tier_id", Long.toString(tierId))
                .register(meterRegistry)
                .increment();
    }

    public void incrementPaymentConflictRefund() {
        paymentConflictRefundCounter.increment();
    }

    public void setOutboxPendingCount(long count) {
        outboxPendingCount.set(Math.max(0L, count));
    }

    public long getOutboxPendingCount() {
        return outboxPendingCount.get();
    }
}
