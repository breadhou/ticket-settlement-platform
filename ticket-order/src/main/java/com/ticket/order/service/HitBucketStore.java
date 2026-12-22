package com.ticket.order.service;

import com.ticket.order.config.OrderProperties;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.time.Duration;

/**
 * Redis-backed transient store for order grab metadata:
 * 1. order:hit_bucket:{orderNo} (TTL 24h): persists the actual hitBucket from cross-bucket borrowing
 *    so OrderCreateTxConsumer and checkLocalTransaction always resolve the exact deducted bucket.
 * 2. order:idem:{orderNo} (TTL 24h): persists X-Idempotency-Key so timeout close / user cancel
 *    populates OrderClosedEvent.idempotencyKey accurately for limit_release.lua.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class HitBucketStore {

    public static final String HIT_BUCKET_KEY_PREFIX = "order:hit_bucket:";
    public static final String IDEMPOTENCY_KEY_PREFIX = "order:idem:";

    private final StringRedisTemplate stringRedisTemplate;
    private final OrderProperties orderProperties;

    public static String hitBucketKey(String orderNo) {
        return HIT_BUCKET_KEY_PREFIX + orderNo;
    }

    public static String idempotencyKey(String orderNo) {
        return IDEMPOTENCY_KEY_PREFIX + orderNo;
    }

    public void saveHitBucket(String orderNo, int hitBucket) {
        if (orderNo == null || orderNo.isBlank()) {
            return;
        }
        Duration ttl = Duration.ofSeconds(Math.max(60L, orderProperties.getReservationTtlSeconds()));
        stringRedisTemplate.opsForValue().set(hitBucketKey(orderNo), Integer.toString(hitBucket), ttl);
    }

    public Integer getHitBucket(String orderNo) {
        if (orderNo == null || orderNo.isBlank()) {
            return null;
        }
        String raw = stringRedisTemplate.opsForValue().get(hitBucketKey(orderNo));
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return Integer.parseInt(raw.trim());
        } catch (NumberFormatException ex) {
            log.warn("Malformed hitBucket in Redis for orderNo={}: {}", orderNo, raw);
            return null;
        }
    }

    public void saveIdempotencyKey(String orderNo, String idemKey) {
        if (orderNo == null || orderNo.isBlank() || idemKey == null || idemKey.isBlank()) {
            return;
        }
        Duration ttl = Duration.ofSeconds(Math.max(60L, orderProperties.getReservationTtlSeconds()));
        stringRedisTemplate.opsForValue().set(idempotencyKey(orderNo), idemKey, ttl);
    }

    public String getIdempotencyKey(String orderNo) {
        if (orderNo == null || orderNo.isBlank()) {
            return null;
        }
        return stringRedisTemplate.opsForValue().get(idempotencyKey(orderNo));
    }
}
