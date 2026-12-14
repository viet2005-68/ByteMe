package org.example.platform.security;

import java.time.Clock;

/**
 * Giới hạn số lần đăng nhập và đăng ký theo cửa sổ cố định, theo từng key.
 *
 * <ul>
 *   <li>{@link #ip}: mọi lượt {@code POST /api/auth/token} theo IP (đếm ở filter, trước khi đọc body).</li>
 *   <li>{@link #attempt}/{@link #failed}/{@link #succeeded}: chỉ lượt <b>sai mật khẩu</b> bị tính. Theo cặp
 *       email + IP với quota nhỏ, nên người khác IP không khóa được tài khoản của nạn nhân; theo riêng email
 *       với quota lớn hơn, chặn dò mật khẩu rải từ nhiều IP. Đăng nhập đúng xóa bộ đếm của cặp.</li>
 *   <li>{@link #registration}: mọi lượt {@code POST /api/auth/register} theo IP.</li>
 * </ul>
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

        /**
         * Xem key đã dùng hết quota chưa mà không tính thêm lượt.
         *
         * @return 0 nếu số lượt đã tính nhỏ hơn {@code limit}, ngược lại số giây tới khi cửa sổ hết hạn (≥ 1)
         */
        long peek(String key, int limit, long windowSeconds, long nowEpochSeconds);

        /** Xóa bộ đếm của key. */
        void reset(String key);
    }

    private final Clock clock;
    private final Store store;
    private final int emailLimit, emailGlobalLimit, ipLimit, registerLimit;
    private final long window, registerWindow;

    public LoginRateLimiter(Clock clock, int emailLimit, int ipLimit, long window) {
        this(clock, new InMemoryLoginStore(), emailLimit, ipLimit, window);
    }

    public LoginRateLimiter(Clock clock, Store store, int emailLimit, int ipLimit, long window) {
        this(clock, store, emailLimit, (int) Math.min(Integer.MAX_VALUE, 5L * emailLimit), ipLimit, window, ipLimit, window);
    }

    public LoginRateLimiter(Clock clock, Store store, int emailLimit, int emailGlobalLimit, int ipLimit, long window,
                            int registerLimit, long registerWindow) {
        if (emailLimit <= 0 || emailGlobalLimit <= 0 || ipLimit <= 0 || window <= 0 || registerLimit <= 0 || registerWindow <= 0)
            throw new IllegalArgumentException("Quota phải dương");
        this.clock = clock; this.store = store;
        this.emailLimit = emailLimit; this.emailGlobalLimit = emailGlobalLimit; this.ipLimit = ipLimit; this.window = window;
        this.registerLimit = registerLimit; this.registerWindow = registerWindow;
    }

    /** Tính một lượt cho bucket theo email (hoặc cặp email + IP khi gọi qua {@link #attempt}). */
    public void email(String email) { take("email:" + email, emailLimit, window); }
    public void ip(String ip) { take("ip:" + ip, ipLimit, window); }
    public void registration(String ip) { take("register-ip:" + ip, registerLimit, registerWindow); }

    /**
     * Trước khi kiểm tra mật khẩu: từ chối nếu email đã sai quá nhiều lần trên mọi IP, rồi giữ một lượt của
     * cặp email + IP. Giữ lượt trước (thay vì chỉ đếm sau khi sai) để nhiều request song song không vượt quota.
     */
    public void attempt(String email, String ip) {
        long retry = store.peek(failuresKey(email), emailGlobalLimit, window, now());
        if (retry > 0) throw new LimitExceeded(retry);
        email(pair(email, ip));
    }

    /** Sai mật khẩu: lượt đã giữ ở {@link #attempt} được tính, thêm một lần sai cho email trên mọi IP. */
    public void failed(String email) {
        store.take(failuresKey(email), emailGlobalLimit, window, now());
    }

    /** Đăng nhập đúng: trả lại quota của cặp email + IP, đăng nhập thường xuyên không bị chặn. */
    public void succeeded(String email, String ip) {
        store.reset("email:" + pair(email, ip));
    }

    private static String pair(String email, String ip) { return email + "|" + ip; }
    private static String failuresKey(String email) { return "email-fail:" + email; }
    private long now() { return clock.instant().getEpochSecond(); }

    private void take(String key, int limit, long window) {
        long retry = store.take(key, limit, window, now());
        if (retry > 0) throw new LimitExceeded(retry);
    }
}
