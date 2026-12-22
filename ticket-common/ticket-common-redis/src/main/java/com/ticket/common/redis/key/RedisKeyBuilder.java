package com.ticket.common.redis.key;

/**
 * Redis Cluster Hash Tag aware key builder.
 * Frozen in specs/03-redis-lua-and-mq-contracts.md.
 *
 * Literal braces {...} are Redis Cluster Hash Tags ensuring multi-key Lua scripts
 * (e.g. stock:{tierId_bucketNo} and resv:{tierId_bucketNo}:{orderNo}) always map to the same slot.
 */
public final class RedisKeyBuilder {

    private RedisKeyBuilder() {
    }

    public static String eventDetailKey(long eventId) {
        return "event:detail:{" + eventId + "}";
    }

    public static String eventLockKey(long eventId) {
        return "lock:event:{" + eventId + "}";
    }

    public static String limitKey(long eventId, long userId) {
        return "limit:{" + eventId + "_" + userId + "}";
    }

    public static String stockKey(long tierId, int bucketNo) {
        return "stock:{" + tierId + "_" + bucketNo + "}";
    }

    public static String reservationKey(long tierId, int bucketNo, String orderNo) {
        if (orderNo == null || orderNo.isBlank()) {
            throw new IllegalArgumentException("orderNo must not be blank");
        }
        return "resv:{" + tierId + "_" + bucketNo + "}:" + orderNo;
    }

    public static String grabTokenKey(long eventId, long userId) {
        return "grab:token:" + eventId + ":" + userId;
    }

    public static String tierBucketModeKey(long tierId) {
        return "stock:mode:{" + tierId + "}";
    }

    /**
     * Extracts the Redis Cluster hash tag according to Redis specification:
     * substring between the first '{' and the first '}' after it (if non-empty).
     */
    public static String extractHashTag(String key) {
        if (key == null) {
            return null;
        }
        int open = key.indexOf('{');
        if (open < 0) {
            return null;
        }
        int close = key.indexOf('}', open + 1);
        if (close <= open + 1) {
            return null;
        }
        return key.substring(open + 1, close);
    }
}
