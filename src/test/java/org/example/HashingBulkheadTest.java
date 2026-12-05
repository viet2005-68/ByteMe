package org.example;

import java.time.Duration;
import java.util.ArrayList;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.example.platform.security.BulkheadPasswordHasher;
import org.example.platform.security.HashingBulkhead;
import org.example.service.PasswordHasher;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class HashingBulkheadTest {
    /** Giữ permit cho tới khi {@code release} được mở. */
    private static Future<?> hold(ExecutorService pool, HashingBulkhead bulkhead, CountDownLatch entered, CountDownLatch release) {
        return pool.submit(() -> bulkhead.call(() -> {
            entered.countDown();
            try { release.await(); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            return null;
        }));
    }

    @Test void rejectsImmediatelyWhenQueueIsFull() throws Exception {
        var bulkhead = new HashingBulkhead(1, 0, Duration.ofSeconds(5));
        var entered = new CountDownLatch(1); var release = new CountDownLatch(1);
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var holder = hold(pool, bulkhead, entered, release);
            entered.await();
            long start = System.nanoTime();
            var e = assertThrows(HashingBulkhead.Rejected.class, () -> bulkhead.call(() -> "x"));
            assertTrue(System.nanoTime() - start < TimeUnit.MILLISECONDS.toNanos(500), "phải từ chối ngay, không chờ maxWait");
            assertEquals(1, e.retryAfter());
            assertEquals(1, bulkhead.rejectedCount());
            release.countDown();
            holder.get(5, TimeUnit.SECONDS);
        }
        assertEquals("ok", bulkhead.call(() -> "ok"));
        assertEquals(0, bulkhead.active());
    }

    @Test void queuedCallerGivesUpAfterMaxWait() throws Exception {
        var bulkhead = new HashingBulkhead(1, 1, Duration.ofMillis(150));
        var entered = new CountDownLatch(1); var release = new CountDownLatch(1);
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var holder = hold(pool, bulkhead, entered, release);
            entered.await();
            long start = System.nanoTime();
            assertThrows(HashingBulkhead.Rejected.class, () -> bulkhead.call(() -> "x"));
            assertTrue(System.nanoTime() - start >= TimeUnit.MILLISECONDS.toNanos(140));
            assertEquals(0, bulkhead.waiting());
            release.countDown();
            holder.get(5, TimeUnit.SECONDS);
        }
    }

    @Test void queuedCallerRunsWhenPermitFreesInTime() throws Exception {
        var bulkhead = new HashingBulkhead(1, 1, Duration.ofSeconds(5));
        var entered = new CountDownLatch(1); var release = new CountDownLatch(1);
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var holder = hold(pool, bulkhead, entered, release);
            entered.await();
            var queued = pool.submit(() -> bulkhead.call(() -> "queued"));
            while (bulkhead.waiting() == 0) Thread.onSpinWait();
            release.countDown();
            assertEquals("queued", queued.get(5, TimeUnit.SECONDS));
            holder.get(5, TimeUnit.SECONDS);
        }
    }

    @Test void neverRunsMoreThanConcurrencyAtOnce() throws Exception {
        var bulkhead = new HashingBulkhead(3, 1_000, Duration.ofSeconds(10));
        var running = new AtomicInteger(); var peak = new AtomicInteger();
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var work = new ArrayList<Future<?>>();
            for (int i = 0; i < 200; i++) work.add(pool.submit(() -> bulkhead.call(() -> {
                peak.accumulateAndGet(running.incrementAndGet(), Math::max);
                try { Thread.sleep(2); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                running.decrementAndGet();
                return null;
            })));
            for (var f : work) f.get(10, TimeUnit.SECONDS);
        }
        assertEquals(3, peak.get());
        assertEquals(0, bulkhead.rejectedCount());
    }

    @Test void hasherDelegatesThroughBulkheadAndReleasesOnFailure() {
        var bulkhead = new HashingBulkhead(1, 0, Duration.ZERO);
        PasswordHasher failing = new PasswordHasher() {
            public String hash(String raw) { throw new IllegalArgumentException("quá dài"); }
            public boolean matches(String raw, String stored) { return raw.equals(stored); }
        };
        var hasher = new BulkheadPasswordHasher(failing, bulkhead);
        assertThrows(IllegalArgumentException.class, () -> hasher.hash("x"));
        assertTrue(hasher.matches("a", "a"));
        assertEquals(0, bulkhead.active());
    }
}
