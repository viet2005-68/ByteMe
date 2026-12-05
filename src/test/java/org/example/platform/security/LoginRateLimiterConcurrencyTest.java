package org.example.platform.security;

import java.time.*;
import java.util.ArrayList;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class LoginRateLimiterConcurrencyTest {
    static final class MutableClock extends Clock {
        volatile Instant time = Instant.parse("2026-12-01T00:00:00Z");
        public ZoneId getZone() { return ZoneOffset.UTC; }
        public Clock withZone(ZoneId z) { return this; }
        public Instant instant() { return time; }
    }

    @Test void eachKeyGetsExactlyItsQuotaUnderContention() throws Exception {
        var quota = new LoginRateLimiter(new MutableClock(), 10, 100, 900);
        int keys = 50;
        var accepted = new AtomicInteger[keys];
        for (int k = 0; k < keys; k++) accepted[k] = new AtomicInteger();
        try (var pool = Executors.newFixedThreadPool(16)) {
            var work = new ArrayList<Future<?>>();
            for (int i = 0; i < keys * 40; i++) {
                int k = i % keys;
                work.add(pool.submit(() -> {
                    try { quota.email("u" + k + "@example.test"); accepted[k].incrementAndGet(); }
                    catch (LoginRateLimiter.LimitExceeded ignored) {}
                }));
            }
            for (var f : work) f.get(10, TimeUnit.SECONDS);
        }
        for (var a : accepted) assertEquals(10, a.get());
    }

    @Test void rejectedAttemptsDoNotExtendTheWindow() {
        var clock = new MutableClock();
        var quota = new LoginRateLimiter(clock, 2, 100, 900);
        quota.email("a"); quota.email("a");
        clock.time = clock.time.plusSeconds(600);
        for (int i = 0; i < 5; i++)
            assertEquals(300, assertThrows(LoginRateLimiter.LimitExceeded.class, () -> quota.email("a")).retryAfter());
        clock.time = clock.time.plusSeconds(300);
        quota.email("a");
    }

    @Test void expiredBucketsAreCleanedUp() {
        var clock = new MutableClock();
        var store = new InMemoryLoginStore();
        var quota = new LoginRateLimiter(clock, store, 10, 100, 900);
        quota.email("first");
        for (int i = 0; i < 500; i++) quota.ip("10.0.0." + i);
        assertEquals(501, store.size());
        clock.time = clock.time.plusSeconds(900);
        quota.email("fresh");
        assertEquals(1, store.size());
    }

    @Test void refusesNewKeysWhenFullButServesExistingOnes() {
        var quota = new LoginRateLimiter(new MutableClock(), 10, 100, 900);
        for (int i = 0; i < InMemoryLoginStore.MAX_KEYS; i++) quota.ip("k" + i);
        assertEquals(900, assertThrows(LoginRateLimiter.LimitExceeded.class, () -> quota.ip("new")).retryAfter());
        quota.ip("k1");
    }
}
