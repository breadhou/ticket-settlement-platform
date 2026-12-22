package com.ticket.common.core.id;

import java.util.function.LongSupplier;

/**
 * Thread-safe 64-bit Snowflake ID generator with clock rollback protection.
 * Bit layout: 1 sign (0) | 41 timestamp ms | 5 datacenterId | 5 workerId | 12 sequence.
 */
public class SnowflakeIdGenerator {

    /**
     * Custom epoch: 2024-01-01T00:00:00Z
     */
    private static final long EPOCH = 1704067200000L;

    private static final long WORKER_ID_BITS = 5L;
    private static final long DATACENTER_ID_BITS = 5L;
    private static final long SEQUENCE_BITS = 12L;

    public static final long MAX_WORKER_ID = ~(-1L << WORKER_ID_BITS);
    public static final long MAX_DATACENTER_ID = ~(-1L << DATACENTER_ID_BITS);
    private static final long SEQUENCE_MASK = ~(-1L << SEQUENCE_BITS);

    private static final long WORKER_ID_SHIFT = SEQUENCE_BITS;
    private static final long DATACENTER_ID_SHIFT = SEQUENCE_BITS + WORKER_ID_BITS;
    private static final long TIMESTAMP_LEFT_SHIFT = SEQUENCE_BITS + WORKER_ID_BITS + DATACENTER_ID_BITS;

    /**
     * Tolerable backward clock drift threshold in milliseconds before failing fast.
     */
    private static final long MAX_BACKWARD_MS = 5L;

    private final long datacenterId;
    private final long workerId;
    private final LongSupplier clock;

    private long sequence = 0L;
    private long lastTimestamp = -1L;

    public SnowflakeIdGenerator(long datacenterId, long workerId) {
        this(datacenterId, workerId, System::currentTimeMillis);
    }

    SnowflakeIdGenerator(long datacenterId, long workerId, LongSupplier clock) {
        if (datacenterId < 0 || datacenterId > MAX_DATACENTER_ID) {
            throw new IllegalArgumentException("datacenterId must be between 0 and " + MAX_DATACENTER_ID);
        }
        if (workerId < 0 || workerId > MAX_WORKER_ID) {
            throw new IllegalArgumentException("workerId must be between 0 and " + MAX_WORKER_ID);
        }
        if (clock == null) {
            throw new IllegalArgumentException("clock must not be null");
        }
        this.datacenterId = datacenterId;
        this.workerId = workerId;
        this.clock = clock;
    }

    public synchronized long nextId() {
        long timestamp = clock.getAsLong();

        if (timestamp < lastTimestamp) {
            long offset = lastTimestamp - timestamp;
            if (offset <= MAX_BACKWARD_MS) {
                timestamp = waitUntilNextTimestamp(lastTimestamp);
            } else {
                throw new IllegalStateException(
                        "Clock moved backwards by " + offset + " ms; refusing to generate Snowflake ID");
            }
        }

        if (timestamp == lastTimestamp) {
            sequence = (sequence + 1) & SEQUENCE_MASK;
            if (sequence == 0) {
                timestamp = tilNextMillis(lastTimestamp);
            }
        } else {
            sequence = 0L;
        }

        lastTimestamp = timestamp;

        return ((timestamp - EPOCH) << TIMESTAMP_LEFT_SHIFT)
                | (datacenterId << DATACENTER_ID_SHIFT)
                | (workerId << WORKER_ID_SHIFT)
                | sequence;
    }

    public String nextIdStr() {
        return Long.toString(nextId());
    }

    public String nextIdWithPrefix(String prefix) {
        return (prefix == null ? "" : prefix) + nextId();
    }

    private long waitUntilNextTimestamp(long targetTimestamp) {
        long ts = clock.getAsLong();
        int spins = 0;
        while (ts < targetTimestamp) {
            if (++spins > 1000) {
                throw new IllegalStateException("Clock did not recover to " + targetTimestamp);
            }
            try {
                Thread.sleep(1L);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("Interrupted while waiting for clock recovery", e);
            }
            ts = clock.getAsLong();
        }
        return ts;
    }

    private long tilNextMillis(long lastTs) {
        long ts = clock.getAsLong();
        while (ts <= lastTs) {
            Thread.onSpinWait();
            ts = clock.getAsLong();
        }
        return ts;
    }
}
