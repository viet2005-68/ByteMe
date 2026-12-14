package org.example;

import java.time.Clock;
import java.util.ArrayList;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.example.platform.security.LoginRateLimiter;
import org.example.platform.security.RedisLoginStore;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.testcontainers.containers.GenericContainer;
import static org.junit.jupiter.api.Assertions.*;

/** Hai "instance" (hai LoginRateLimiter, hai kết nối Redis riêng) phải dùng chung một quota. */
class RedisLoginStoreIntegrationTest {
    static final GenericContainer<?> REDIS = new GenericContainer<>("redis:7.4-alpine").withExposedPorts(6379);
    static LettuceConnectionFactory first, second;

    @BeforeAll static void start() {
        REDIS.start();
        first = connect(); second = connect();
    }

    @AfterAll static void stop() {
        first.destroy(); second.destroy();
        REDIS.stop();
    }

    static LettuceConnectionFactory connect() {
        var f = new LettuceConnectionFactory(REDIS.getHost(), REDIS.getMappedPort(6379));
        f.afterPropertiesSet();
        f.start();
        return f;
    }

    static LoginRateLimiter limiter(LettuceConnectionFactory f, String prefix) {
        return new LoginRateLimiter(Clock.systemUTC(), new RedisLoginStore(new StringRedisTemplate(f), prefix), 10, 100, 900);
    }

    @Test void quotaIsSharedAcrossInstancesUnderContention() throws Exception {
        var a = limiter(first, "t1:"); var b = limiter(second, "t1:");
        var accepted = new AtomicInteger();
        try (var pool = Executors.newFixedThreadPool(16)) {
            var work = new ArrayList<Future<?>>();
            for (int i = 0; i < 60; i++) {
                var target = i % 2 == 0 ? a : b;
                work.add(pool.submit(() -> {
                    try { target.email("same@example.test"); accepted.incrementAndGet(); }
                    catch (LoginRateLimiter.LimitExceeded ignored) {}
                }));
            }
            for (var f : work) f.get(10, TimeUnit.SECONDS);
        }
        assertEquals(10, accepted.get());
        long retry = assertThrows(LoginRateLimiter.LimitExceeded.class, () -> a.email("same@example.test")).retryAfter();
        assertTrue(retry > 0 && retry <= 900, "Retry-After lấy từ TTL của key: " + retry);
        b.email("other@example.test");
    }

    @Test void peekDoesNotCountAndResetDeletesTheKey() {
        var store = new RedisLoginStore(new StringRedisTemplate(first), "t3:");
        assertEquals(0, store.peek("k", 2, 900, 0));
        store.take("k", 2, 900, 0);
        assertEquals(0, store.peek("k", 2, 900, 0));
        store.take("k", 2, 900, 0);
        long retry = store.peek("k", 2, 900, 0);
        assertTrue(retry > 0 && retry <= 900, "Retry-After lấy từ TTL của key: " + retry);
        store.reset("k");
        assertEquals(0, store.peek("k", 2, 900, 0));
        assertEquals(0, store.take("k", 1, 900, 0));
    }

    @Test void failuresOnOneInstanceLockTheEmailOnTheOther() {
        var a = new LoginRateLimiter(Clock.systemUTC(), new RedisLoginStore(new StringRedisTemplate(first), "t4:"), 10, 3, 100, 900, 5, 3600);
        var b = new LoginRateLimiter(Clock.systemUTC(), new RedisLoginStore(new StringRedisTemplate(second), "t4:"), 10, 3, 100, 900, 5, 3600);
        for (int i = 0; i < 3; i++) {
            var target = i % 2 == 0 ? a : b;
            target.attempt("victim@example.test", "198.51.100." + i);
            target.failed("victim@example.test");
        }
        assertThrows(LoginRateLimiter.LimitExceeded.class, () -> b.attempt("victim@example.test", "10.0.0.1"));
    }

    @Test void windowExpiresWithTheKey() throws Exception {
        var store = new RedisLoginStore(new StringRedisTemplate(first), "t2:");
        assertEquals(0, store.take("k", 1, 1, 0));
        assertTrue(store.take("k", 1, 1, 0) >= 1);
        Thread.sleep(2_100);
        assertEquals(0, store.take("k", 1, 1, 0));
    }
}
