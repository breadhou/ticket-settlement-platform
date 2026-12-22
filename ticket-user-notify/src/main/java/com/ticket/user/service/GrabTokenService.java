package com.ticket.user.service;

import com.ticket.common.redis.key.RedisKeyBuilder;
import com.ticket.user.config.UserProperties;
import com.ticket.user.dto.GrabTokenResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.Collections;
import java.util.UUID;

/**
 * Short-lived one-time anti-bot grab token service backed by Redis + Lua atomic GET+DEL.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class GrabTokenService {

    private static final String TOKEN_PREFIX = "gt_";

    private final StringRedisTemplate stringRedisTemplate;
    private final DefaultRedisScript<Long> grabTokenVerifyScript;
    private final UserProperties userProperties;

    public GrabTokenResponse issueGrabToken(long eventId, long userId) {
        long ttlSeconds = userProperties.getGrabToken().getTtlSeconds();
        String token = TOKEN_PREFIX + UUID.randomUUID().toString().replace("-", "");
        String key = RedisKeyBuilder.grabTokenKey(eventId, userId);

        stringRedisTemplate.opsForValue().set(key, token, Duration.ofSeconds(ttlSeconds));
        log.debug("Issued grab token: eventId={}, userId={}, ttl={}s", eventId, userId, ttlSeconds);

        return GrabTokenResponse.builder()
                .eventId(eventId)
                .grabToken(token)
                .expireSeconds(ttlSeconds)
                .build();
    }

    /**
     * Atomically verifies and deletes the one-time grab token using a Redis Lua script.
     * Returns true ONLY if the stored token matched and was consumed by this call.
     */
    public boolean verifyAndConsumeGrabToken(Long eventId, Long userId, String grabToken) {
        if (eventId == null || userId == null || grabToken == null || grabToken.isBlank()) {
            return false;
        }
        String key = RedisKeyBuilder.grabTokenKey(eventId, userId);
        Long result = stringRedisTemplate.execute(
                grabTokenVerifyScript,
                Collections.singletonList(key),
                grabToken.trim());
        boolean consumed = Long.valueOf(1L).equals(result);
        log.debug("Verify grab token: eventId={}, userId={}, consumed={}", eventId, userId, consumed);
        return consumed;
    }
}
