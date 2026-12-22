package com.ticket.inventory.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

@Data
@ConfigurationProperties(prefix = "ticket.inventory")
public class InventoryProperties {

    private long cacheDetailTtlSeconds = 600L;
    private int cacheDetailJitterSeconds = 120;
    private long cacheNullTtlSeconds = 60L;

    private long caffeineDetailTtlSeconds = 30L;
    private long caffeineDetailMaxSize = 1000L;

    private long caffeineSnapshotTtlSeconds = 1L;
    private long caffeineSnapshotMaxSize = 1000L;

    private long tailMergeFixedDelayMs = 2000L;
    private int tailMergeMinThreshold = 32;
    private int tailMergePercent = 5;

    private long lockWaitSeconds = 3L;
    private long lockLeaseSeconds = 10L;

    private int defaultBucketCount = 16;

    private long outboxPollDelayMs = 1000L;
    private int outboxBatchSize = 50;
    private int outboxMaxRetry = 10;
}
