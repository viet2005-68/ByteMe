package org.example.platform.security;

import java.time.Clock;

/**
 * Giới hạn số lần login theo cửa sổ cố định, theo từng key (email/IP).
 *
 * <p>Phần đếm nằm sau {@link Store}: {@link InMemoryLoginStore} cho một instance (mặc định),
 * {@link RedisLoginStore} khi nhiều instance backend chạy sau load balancer cần dùng chung bộ đếm.
 */
public final class LoginRateLimiter {
    public static final class LimitExceeded extends RuntimeException {
        private final long retry;
        public LimitExceeded(long retry) { super("LOGIN_RATE_LIMITED", null, false, false); this.retry = retry; }
        public long retryAfter() { return retry; }
    }

    /** Lưu trữ bộ đếm theo key. */
    public interface Store {
        /**
         * Tính một lượt cho {@code key}.
         *
         * @return 0 nếu còn quota, ngược lại số giây tới khi cửa sổ của key hết hạn (≥ 1)
         */
        long take(String key, int limit, long windowSeconds, long nowEpochSeconds);
    }

    private final Clock clock;
    private final Store store;
    private final int emailLimit, ipLimit;
    private final long window;

    public LoginRateLimiter(Clock clock, int emailLimit, int ipLimit, long window) {
        this(clock, new InMemoryLoginStore(), emailLimit, ipLimit, window);
    }

    public LoginRateLimiter(Clock clock, Store store, int emailLimit, int ipLimit, long window) {
        if (emailLimit <= 0 || ipLimit <= 0 || window <= 0) throw new IllegalArgumentException("Quota phải dương");
        this.clock = clock; this.store = store; this.emailLimit = emailLimit; this.ipLimit = ipLimit; this.window = window;
    }

    public void email(String email) { take("email:" + email, emailLimit); }
    public void ip(String ip) { take("ip:" + ip, ipLimit); }

    private void take(String key, int limit) {
        long retry = store.take(key, limit, window, clock.instant().getEpochSecond());
        if (retry > 0) throw new LimitExceeded(retry);
    }
}
