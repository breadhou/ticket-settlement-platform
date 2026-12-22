package com.ticket.common.core.id;

import org.junit.jupiter.api.Test;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;

class SnowflakeIdGeneratorTest {

    @Test
    void shouldGenerateUniqueIdsUnderHighConcurrency() throws Exception {
        SnowflakeIdGenerator generator = new SnowflakeIdGenerator(1, 3);
        int threads = 8;
        int perThread = 10_000;
        int total = threads * perThread;

        Set<Long> ids = ConcurrentHashMap.newKeySet(total);
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch startGate = new CountDownLatch(1);
        CountDownLatch doneGate = new CountDownLatch(threads);

        for (int t = 0; t < threads; t++) {
            pool.submit(() -> {
                try {
                    startGate.await();
                    for (int i = 0; i < perThread; i++) {
                        long id = generator.nextId();
                        assertTrue(id > 0);
                        ids.add(id);
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    fail("Interrupted");
                } finally {
                    doneGate.countDown();
                }
            });
        }

        startGate.countDown();
        assertTrue(doneGate.await(15, TimeUnit.SECONDS));
        pool.shutdownNow();

        assertEquals(total, ids.size(), "All concurrently generated Snowflake IDs must be unique");
    }

    @Test
    void shouldGenerateMonotonicallyIncreasingIdsInSingleThread() {
        SnowflakeIdGenerator generator = new SnowflakeIdGenerator(2, 5);
        long prev = 0L;
        for (int i = 0; i < 5_000; i++) {
            long current = generator.nextId();
            assertTrue(current > prev, "Snowflake ID must strictly increase");
            prev = current;
        }
        assertTrue(generator.nextIdWithPrefix("ORD").startsWith("ORD"));
    }

    @Test
    void shouldFailFastOnLargeClockRollback() {
        AtomicLong fakeClock = new AtomicLong(1_750_000_000_000L);
        SnowflakeIdGenerator generator = new SnowflakeIdGenerator(1, 1, fakeClock::get);

        long first = generator.nextId();
        assertTrue(first > 0);

        // Move clock backwards by 50ms (> 5ms tolerance)
        fakeClock.addAndGet(-50L);
        IllegalStateException ex = assertThrows(IllegalStateException.class, generator::nextId);
        assertTrue(ex.getMessage().contains("Clock moved backwards"));
    }

    @Test
    void shouldRecoverFromSmallClockRollback() {
        AtomicLong fakeClock = new AtomicLong(1_750_000_000_000L);
        SnowflakeIdGenerator generator = new SnowflakeIdGenerator(1, 1, () -> {
            long val = fakeClock.get();
            // Simulate clock ticking forward on subsequent checks
            fakeClock.incrementAndGet();
            return val;
        });

        long first = generator.nextId();
        // Roll back by 2ms (<= 5ms tolerance)
        fakeClock.set(1_749_999_999_998L);
        long second = generator.nextId();
        assertTrue(second > first);
    }

    @Test
    void shouldRejectInvalidDatacenterOrWorkerId() {
        assertThrows(IllegalArgumentException.class, () -> new SnowflakeIdGenerator(-1, 0));
        assertThrows(IllegalArgumentException.class, () -> new SnowflakeIdGenerator(32, 0));
        assertThrows(IllegalArgumentException.class, () -> new SnowflakeIdGenerator(0, -1));
        assertThrows(IllegalArgumentException.class, () -> new SnowflakeIdGenerator(0, 32));
    }
}
