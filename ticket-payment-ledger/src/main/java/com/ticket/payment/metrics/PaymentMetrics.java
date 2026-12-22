package com.ticket.payment.metrics;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.stereotype.Component;

import java.util.concurrent.atomic.AtomicLong;

/**
 * Prometheus business metrics for payment, conflict auto-refund, outbox backlog, and reconciliation diffs.
 * Aligned with specs/04-sdd-acceptance-checklist.md (AC-5.5, AC-E2E.4).
 */
@Component
public class PaymentMetrics {

    public static final String METRIC_RECONCILE_DIFF_TOTAL = "ticket_reconcile_diff_total";
    public static final String METRIC_OUTBOX_PENDING_GAUGE = "ticket_outbox_pending_gauge";
    public static final String METRIC_PAYMENT_CONFLICT_REFUND_TOTAL = "ticket_payment_conflict_refund_total";

    private final MeterRegistry meterRegistry;
    private final AtomicLong outboxPendingCount = new AtomicLong(0L);

    public PaymentMetrics(MeterRegistry meterRegistry) {
        this.meterRegistry = meterRegistry;
        Gauge.builder(METRIC_OUTBOX_PENDING_GAUGE, outboxPendingCount, AtomicLong::get)
                .description("Current pending transactional outbox messages in ticket-payment-ledger")
                .register(meterRegistry);
    }

    public void recordReconcileDiff(String diffType, String handleStatus) {
        Counter.builder(METRIC_RECONCILE_DIFF_TOTAL)
                .description("Total financial reconciliation differences detected")
                .tag("diff_type", diffType)
                .tag("handle_status", handleStatus)
                .register(meterRegistry)
                .increment();
    }

    public void recordConflictRefund(String reason) {
        Counter.builder(METRIC_PAYMENT_CONFLICT_REFUND_TOTAL)
                .description("Total automatic conflict reversal refunds executed by payment-ledger")
                .tag("reason", reason)
                .register(meterRegistry)
                .increment();
    }

    public void updateOutboxPendingGauge(long count) {
        outboxPendingCount.set(Math.max(0L, count));
    }

    public void incrementOutboxPending() {
        outboxPendingCount.incrementAndGet();
    }

    public void decrementOutboxPending() {
        outboxPendingCount.updateAndGet(cur -> Math.max(0L, cur - 1L));
    }
}
