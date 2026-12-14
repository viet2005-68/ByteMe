package org.example.platform.security;

import java.time.Clock;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * Giới hạn tần suất cho các API tốn tài nguyên, theo cửa sổ cố định và dùng chung {@link LoginRateLimiter.Store}
 * với rate limiter đăng nhập (bộ nhớ một instance hoặc Redis khi chạy nhiều instance).
 *
 * <p>Mỗi request khớp tối đa một {@link Rule} (quy tắc đầu tiên khớp). Request không khớp quy tắc nào không bị đếm.
 */
public final class ApiRateLimiter {
    /** Đếm theo tài khoản đã đăng nhập (chưa đăng nhập thì theo IP) hoặc luôn theo IP. */
    public enum Subject { USER, IP }

    /**
     * @param path đường dẫn chính xác, hoặc tiền tố khi {@code prefix} (khớp {@code path} và {@code path/...})
     */
    public record Rule(String name, Subject subject, int limit, Set<String> methods, String path, boolean prefix) {
        public Rule {
            if (limit <= 0) throw new IllegalArgumentException("Quota phải dương: " + name);
        }

        boolean matches(String method, String requestPath) {
            if (!methods.contains(method)) return false;
            return prefix ? requestPath.equals(path) || requestPath.startsWith(path + "/") : requestPath.equals(path);
        }
    }

    private final Clock clock;
    private final LoginRateLimiter.Store store;
    private final long window;
    private final List<Rule> rules;

    public ApiRateLimiter(Clock clock, LoginRateLimiter.Store store, long window, List<Rule> rules) {
        if (window <= 0) throw new IllegalArgumentException("Cửa sổ phải dương");
        this.clock = clock; this.store = store; this.window = window; this.rules = List.copyOf(rules);
    }

    public Optional<Rule> match(String method, String path) {
        return rules.stream().filter(rule -> rule.matches(method, path)).findFirst();
    }

    /** @return 0 nếu còn quota, ngược lại số giây nên chờ (Retry-After). */
    public long take(Rule rule, String subject) {
        return store.take("api:" + rule.name() + ":" + subject, rule.limit(), window, clock.instant().getEpochSecond());
    }
}
