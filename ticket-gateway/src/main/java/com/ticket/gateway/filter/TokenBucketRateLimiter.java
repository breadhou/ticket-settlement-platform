package com.ticket.gateway.filter;

import java.util.function.LongSupplier;

/**
 * Thread-safe token bucket rate limiter with injectable nanosecond clock for deterministic tests.
 */
public class TokenBucketRateLimiter {

    private static final double NANOS_PER_SECOND = 1_000_000_000.0;

    private final long refillPerSecond;
    private final long capacity;
    private final LongSupplier nanoClock;

    private double availableTokens;
    private long lastRefillNanos;

    public TokenBucketRateLimiter(long refillPerSecond, long capacity) {
        this(refillPerSecond, capacity, System::nanoTime);
    }

    public TokenBucketRateLimiter(long refillPerSecond, long capacity, LongSupplier nanoClock) {
        if (refillPerSecond <= 0) {
            throw new IllegalArgumentException("refillPerSecond must be positive");
        }
        if (capacity <= 0) {
            throw new IllegalArgumentException("capacity must be positive");
        }
        if (nanoClock == null) {
            throw new IllegalArgumentException("nanoClock must not be null");
        }
        this.refillPerSecond = refillPerSecond;
        this.capacity = capacity;
        this.nanoClock = nanoClock;
        this.availableTokens = capacity;
        this.lastRefillNanos = nanoClock.getAsLong();
    }

    public synchronized boolean tryAcquire() {
        refill();
        if (availableTokens >= 1.0) {
            availableTokens -= 1.0;
            return true;
        }
        return false;
    }

    private void refill() {
        long now = nanoClock.getAsLong();
        long elapsed = now - lastRefillNanos;
        if (elapsed <= 0) {
            return;
        }
        double added = (elapsed / NANOS_PER_SECOND) * refillPerSecond;
        availableTokens = Math.min(capacity, availableTokens + added);
        lastRefillNanos = now;
    }
}
