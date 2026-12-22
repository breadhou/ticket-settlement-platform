package com.ticket.inventory.config;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.stereotype.Component;

import java.util.concurrent.atomic.AtomicLong;

/**
 * Prometheus business metrics exposed by ticket-inventory (AC-3.5 / AC-E2E.4).
 */
@Component
public class InventoryMetrics {

    public static final String METRIC_BUCKET_BORROW_TOTAL = "ticket_bucket_borrow_total";
    public static final String METRIC_OUTBOX_PENDING_GAUGE = "ticket_outbox_pending_gauge";

    private final Counter bucketBorrowCounter;
    private final AtomicLong outboxPendingCount = new AtomicLong(0L);

    public InventoryMetrics(MeterRegistry meterRegistry) {
        this.bucketBorrowCounter = Counter.builder(METRIC_BUCKET_BORROW_TOTAL)
                .description("Total count of tail-stock bucket merge/borrow operations to bucket 0")
                .register(meterRegistry);

        Gauge.builder(METRIC_OUTBOX_PENDING_GAUGE, outboxPendingCount, AtomicLong::get)
                .description("Current number of pending outbox messages in db_ticket_inventory")
                .register(meterRegistry);
    }

    public void recordBucketBorrow() {
        bucketBorrowCounter.increment();
    }

    public void setOutboxPendingCount(long count) {
        outboxPendingCount.set(Math.max(0L, count));
    }

    public long getOutboxPendingCount() {
        return outboxPendingCount.get();
    }

    public double getBucketBorrowCount() {
        return bucketBorrowCounter.count();
    }
}
