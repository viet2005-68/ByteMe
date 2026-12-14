package org.example.platform.security;

import java.io.IOException;
import java.util.concurrent.atomic.AtomicLong;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;
import org.example.common.ApiError;
import org.example.shared.api.AuthenticatedUser;

/**
 * Áp {@link ApiRateLimiter} sau bước xác thực JWT (để biết tài khoản), trước bước phân quyền và controller.
 * Vượt quota thì trả {@code 429 RATE_LIMITED} + {@code Retry-After} mà không chạm tới DB.
 *
 * <p>Khác filter đăng nhập: bộ đếm dùng chung (Redis) lỗi thì <b>cho request đi tiếp</b>. Giới hạn ở đây bảo vệ
 * tài nguyên, không bảo vệ mật khẩu, nên Redis gián đoạn không được làm dừng đặt món.
 */
public final class ApiRateLimitFilter extends OncePerRequestFilter {
    private static final Logger log = LoggerFactory.getLogger(ApiRateLimitFilter.class);
    private static final long WARN_INTERVAL_NANOS = 10_000_000_000L;

    private final ApiRateLimiter limiter;
    private final ObjectMapper json;
    private final AtomicLong nextWarn = new AtomicLong(System.nanoTime());

    public ApiRateLimitFilter(ApiRateLimiter limiter, ObjectMapper json) {
        this.limiter = limiter;
        this.json = json;
    }

    @Override protected void doFilterInternal(HttpServletRequest r, HttpServletResponse s, FilterChain chain)
            throws ServletException, IOException {
        var rule = limiter.match(r.getMethod(), r.getServletPath());
        if (rule.isPresent()) {
            try {
                long retry = limiter.take(rule.get(), subject(rule.get(), r));
                if (retry > 0) {
                    s.setStatus(429); s.setContentType("application/json");
                    s.setHeader("Retry-After", Long.toString(retry)); s.setHeader("Cache-Control", "no-store");
                    json.writeValue(s.getOutputStream(), new ApiError(429, "RATE_LIMITED",
                            "Quá nhiều yêu cầu, vui lòng thử lại sau.", r.getRequestURI()));
                    return;
                }
            } catch (DataAccessException e) {
                warnStoreDown(e);
            }
        }
        chain.doFilter(r, s);
    }

    private static String subject(ApiRateLimiter.Rule rule, HttpServletRequest r) {
        if (rule.subject() == ApiRateLimiter.Subject.USER) {
            var auth = SecurityContextHolder.getContext().getAuthentication();
            if (auth != null && auth.getPrincipal() instanceof AuthenticatedUser user) return "user:" + user.userId();
        }
        return "ip:" + r.getRemoteAddr();
    }

    // Tối đa một dòng log mỗi 10 s: khi Redis lỗi, mọi request đều đi qua đây.
    private void warnStoreDown(DataAccessException e) {
        long due = nextWarn.get(), now = System.nanoTime();
        if (now - due >= 0 && nextWarn.compareAndSet(due, now + WARN_INTERVAL_NANOS))
            log.warn("Bộ đếm rate limit không phản hồi, tạm bỏ qua giới hạn API: {}", e.toString());
    }
}
