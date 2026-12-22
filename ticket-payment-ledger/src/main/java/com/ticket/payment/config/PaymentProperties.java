package com.ticket.payment.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * Externalized configuration properties for ticket-payment-ledger.
 */
@Data
@Component
@ConfigurationProperties(prefix = "ticket.payment")
public class PaymentProperties {

    /**
     * Shared HMAC-SHA256 secret used to sign & verify mock payment channel callbacks.
     */
    private String mockChannelSecret = "mock-pay-channel-hmac-secret-2026";

    private Snowflake snowflake = new Snowflake();
    private Outbox outbox = new Outbox();
    private Reconcile reconcile = new Reconcile();

    @Data
    public static class Snowflake {
        private long datacenterId = 1L;
        private long workerId = 4L;
    }

    @Data
    public static class Outbox {
        private long pollFixedDelayMs = 1000L;
        private int batchSize = 50;
        private int maxRetry = 10;
    }

    @Data
    public static class Reconcile {
        private String realtimeCron = "0 */15 * * * ?";
        private String t1Cron = "0 0 2 * * ?";
    }
}
