package com.ticket.user.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * Configuration properties for ticket-user-notify.
 */
@Data
@Component
@ConfigurationProperties(prefix = "ticket.user")
public class UserProperties {

    private JwtProperties jwt = new JwtProperties();
    private IdCardProperties idCard = new IdCardProperties();
    private GrabTokenProperties grabToken = new GrabTokenProperties();
    private SnowflakeProperties snowflake = new SnowflakeProperties();

    @Data
    public static class JwtProperties {
        private String secret = "ticket-settlement-platform-jwt-secret-key-2026-hs256";
        private long expireSeconds = 7200L;
    }

    @Data
    public static class IdCardProperties {
        private String salt = "ticket-salt-2026";
    }

    @Data
    public static class GrabTokenProperties {
        private long ttlSeconds = 30L;
    }

    @Data
    public static class SnowflakeProperties {
        private long datacenterId = 1L;
        private long workerId = 1L;
    }
}
