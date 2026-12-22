package com.ticket.order.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * Externalized configuration properties for ticket-order.
 */
@Data
@Component
@ConfigurationProperties(prefix = "ticket.order")
public class OrderProperties {

    private long datacenterId = 1L;
    private long workerId = 1L;
    private int orderExpireMinutes = 15;
    private long delayCloseSeconds = 900L;
    private int bucketProbeMax = 3;
    private long reservationTtlSeconds = 86_400L;
    private long soldOutCacheTtlMillis = 1000L;
    private long tierCacheTtlSeconds = 3L;
    private long bucketModeCacheTtlMillis = 1000L;
    private int outboxMaxRetry = 10;
    private int outboxBatchSize = 100;
    private long outboxPollIntervalMs = 3000L;
    private int timeoutScanBatchSize = 100;
    private long timeoutScanIntervalMs = 30_000L;

    private int grabPoolCoreSize = 64;
    private int grabPoolMaxSize = 128;
    private int grabPoolQueueCapacity = 64;

    private int outboxPoolCoreSize = 4;
    private int outboxPoolMaxSize = 16;
    private int outboxPoolQueueCapacity = 500;
}
