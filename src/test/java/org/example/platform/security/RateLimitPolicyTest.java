package org.example.platform.security;

import java.time.*;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.example.shared.api.AuthenticatedUser;
import org.example.shared.api.Role;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import static org.junit.jupiter.api.Assertions.*;

/** Chính sách rate limit pha 2 (ADR-08): đăng nhập chỉ tính lượt sai, đăng ký theo IP, API theo tài khoản/IP. */
class RateLimitPolicyTest {
    static final class MutableClock extends Clock {
        volatile Instant time = Instant.parse("2026-12-01T00:00:00Z");
        public ZoneId getZone() { return ZoneOffset.UTC; }
        public Clock withZone(ZoneId z) { return this; }
        public Instant instant() { return time; }
    }

    final MutableClock clock = new MutableClock();
    final InMemoryLoginStore store = new InMemoryLoginStore();

    LoginRateLimiter login(int pair, int global) {
        return new LoginRateLimiter(clock, store, pair, global, 100, 900, 3, 3600);
    }

    @AfterEach void clearContext() { SecurityContextHolder.clearContext(); }

    @Test void successfulLoginsDoNotUseTheQuota() {
        var limiter = login(3, 10);
        for (int i = 0; i < 50; i++) {
            limiter.attempt("a@example.test", "10.0.0.1");
            limiter.succeeded("a@example.test", "10.0.0.1");
        }
    }

    @Test void failuresFromOneIpDoNotLockTheOwnerOnAnotherIp() {
        var limiter = login(3, 10);
        for (int i = 0; i < 3; i++) {
            limiter.attempt("victim@example.test", "203.0.113.9");
            limiter.failed("victim@example.test");
        }
        assertEquals(900, assertThrows(LoginRateLimiter.LimitExceeded.class,
                () -> limiter.attempt("victim@example.test", "203.0.113.9")).retryAfter());
        limiter.attempt("victim@example.test", "10.0.0.1");
    }

    @Test void failuresSpreadOverManyIpsLockTheEmailEverywhere() {
        var limiter = login(3, 4);
        for (int i = 0; i < 4; i++) {
            limiter.attempt("victim@example.test", "198.51.100." + i);
            limiter.failed("victim@example.test");
        }
        assertThrows(LoginRateLimiter.LimitExceeded.class, () -> limiter.attempt("victim@example.test", "10.0.0.1"));
        limiter.attempt("other@example.test", "10.0.0.1");
        clock.time = clock.time.plusSeconds(900);
        limiter.attempt("victim@example.test", "10.0.0.1");
    }

    @Test void successResetsOnlyItsOwnPair() {
        var limiter = login(2, 10);
        limiter.attempt("a@example.test", "10.0.0.1"); limiter.failed("a@example.test");
        limiter.attempt("a@example.test", "10.0.0.1"); limiter.failed("a@example.test");
        assertThrows(LoginRateLimiter.LimitExceeded.class, () -> limiter.attempt("a@example.test", "10.0.0.1"));
        limiter.attempt("a@example.test", "10.0.0.2");
        limiter.succeeded("a@example.test", "10.0.0.2");
        assertThrows(LoginRateLimiter.LimitExceeded.class, () -> limiter.attempt("a@example.test", "10.0.0.1"));
    }

    @Test void registrationHasItsOwnQuotaAndWindow() {
        var limiter = login(3, 10);
        for (int i = 0; i < 3; i++) limiter.registration("10.0.0.1");
        assertEquals(3600, assertThrows(LoginRateLimiter.LimitExceeded.class, () -> limiter.registration("10.0.0.1")).retryAfter());
        limiter.ip("10.0.0.1");
        limiter.registration("10.0.0.2");
        clock.time = clock.time.plusSeconds(3600);
        limiter.registration("10.0.0.1");
    }

    @Test void peekDoesNotCountAndResetForgetsTheKey() {
        long now = clock.instant().getEpochSecond();
        assertEquals(0, store.peek("k", 2, 60, now));
        store.take("k", 2, 60, now);
        assertEquals(0, store.peek("k", 2, 60, now));
        store.take("k", 2, 60, now);
        assertEquals(60, store.peek("k", 2, 60, now));
        assertEquals(60, store.peek("k", 2, 60, now));
        assertEquals(0, store.peek("k", 2, 60, now + 60));
        store.reset("k");
        assertEquals(0, store.peek("k", 2, 60, now));
        assertEquals(0, store.size());
    }

    ApiRateLimiter api(LoginRateLimiter.Store backing) {
        return new ApiRateLimiter(clock, backing, 60, List.of(
                new ApiRateLimiter.Rule("checkout", ApiRateLimiter.Subject.USER, 2, Set.of("POST"), "/api/orders", false),
                new ApiRateLimiter.Rule("cart-write", ApiRateLimiter.Subject.USER, 2, Set.of("POST", "PUT", "DELETE"), "/api/cart", true),
                new ApiRateLimiter.Rule("search", ApiRateLimiter.Subject.IP, 2, Set.of("GET"), "/api/foods/search", false)));
    }

    static MockHttpServletResponse call(ApiRateLimitFilter filter, String method, String path, String ip, AtomicInteger passed) throws Exception {
        var request = new MockHttpServletRequest(method, path);
        request.setServletPath(path);
        request.setRemoteAddr(ip);
        var response = new MockHttpServletResponse();
        filter.doFilter(request, response, (r, s) -> passed.incrementAndGet());
        return response;
    }

    static void signIn(String userId) {
        var user = new AuthenticatedUser(userId, Role.CUSTOMER);
        SecurityContextHolder.getContext().setAuthentication(UsernamePasswordAuthenticationToken.authenticated(user, "", List.of()));
    }

    @Test void checkoutIsCountedPerAccountNotPerIp() throws Exception {
        var filter = new ApiRateLimitFilter(api(store), new ObjectMapper());
        var passed = new AtomicInteger();
        signIn("7");
        assertEquals(200, call(filter, "POST", "/api/orders", "10.0.0.1", passed).getStatus());
        assertEquals(200, call(filter, "POST", "/api/orders", "10.0.0.2", passed).getStatus());
        var limited = call(filter, "POST", "/api/orders", "10.0.0.3", passed);
        assertEquals(429, limited.getStatus());
        assertEquals("60", limited.getHeader("Retry-After"));
        assertEquals("no-store", limited.getHeader("Cache-Control"));
        assertTrue(limited.getContentAsString().contains("\"code\":\"RATE_LIMITED\""));
        signIn("8");
        assertEquals(200, call(filter, "POST", "/api/orders", "10.0.0.1", passed).getStatus());
        assertEquals(3, passed.get());
    }

    @Test void searchIsCountedPerIpAndOnlyMatchingRoutesAreCounted() throws Exception {
        var filter = new ApiRateLimitFilter(api(store), new ObjectMapper());
        var passed = new AtomicInteger();
        for (int i = 0; i < 2; i++) assertEquals(200, call(filter, "GET", "/api/foods/search", "10.0.0.1", passed).getStatus());
        assertEquals(429, call(filter, "GET", "/api/foods/search", "10.0.0.1", passed).getStatus());
        assertEquals(200, call(filter, "GET", "/api/foods/search", "10.0.0.2", passed).getStatus());
        signIn("7");
        for (int i = 0; i < 5; i++) {
            assertEquals(200, call(filter, "GET", "/api/foods", "10.0.0.1", passed).getStatus());
            assertEquals(200, call(filter, "GET", "/api/cart", "10.0.0.1", passed).getStatus());
            assertEquals(200, call(filter, "POST", "/api/ordersX", "10.0.0.1", passed).getStatus());
        }
        call(filter, "POST", "/api/cart/items", "10.0.0.1", passed);
        call(filter, "PUT", "/api/cart/items/3", "10.0.0.1", passed);
        assertEquals(429, call(filter, "DELETE", "/api/cart/items/3", "10.0.0.1", passed).getStatus());
    }

    @Test void sharedStoreOutageLetsApiRequestsThrough() throws Exception {
        var down = new LoginRateLimiter.Store() {
            public long take(String key, int limit, long window, long now) { throw new DataAccessResourceFailureException("redis down"); }
            public long peek(String key, int limit, long window, long now) { throw new DataAccessResourceFailureException("redis down"); }
            public void reset(String key) { throw new DataAccessResourceFailureException("redis down"); }
        };
        var filter = new ApiRateLimitFilter(api(down), new ObjectMapper());
        var passed = new AtomicInteger();
        signIn("7");
        for (int i = 0; i < 5; i++) assertEquals(200, call(filter, "POST", "/api/orders", "10.0.0.1", passed).getStatus());
        assertEquals(5, passed.get());
    }
}
