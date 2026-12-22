package com.ticket.gateway.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * Gateway JWT and rate-limiting configuration properties.
 */
@Data
@Component("ticketGatewayProperties")
@ConfigurationProperties(prefix = "gateway")
public class GatewayProperties {

    private JwtProperties jwt = new JwtProperties();
    private RateLimitProperties rateLimit = new RateLimitProperties();

    @Data
    public static class JwtProperties {
        private String secret = "ticket-settlement-platform-jwt-secret-key-2026-hs256";
    }

    @Data
    public static class RateLimitProperties {
        private boolean enabled = true;
        private long globalQps = 1000L;
        private long globalBurst = 1000L;
        private long grabQps = 200L;
        private long grabBurst = 200L;
    }
}
