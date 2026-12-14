package org.example.platform.security;
import java.io.IOException;
import jakarta.servlet.*;
import jakarta.servlet.http.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.dao.DataAccessException;
import org.springframework.web.filter.OncePerRequestFilter;
import org.example.common.ApiError;
/** Đếm theo IP mọi lượt đăng nhập và đăng ký, trước khi đọc body (body hỏng vẫn bị tính). */
public final class LoginIpFilter extends OncePerRequestFilter {
    static final String TOKEN="/api/auth/token", REGISTER="/api/auth/register";
    private final LoginRateLimiter limiter;private final ObjectMapper json;
    public LoginIpFilter(LoginRateLimiter limiter,ObjectMapper json) { this.limiter=limiter;this.json=json; }
    @Override protected boolean shouldNotFilter(HttpServletRequest r) {
        return !r.getMethod().equals("POST") || !(r.getServletPath().equals(TOKEN) || r.getServletPath().equals(REGISTER));
    }
    @Override protected void doFilterInternal(HttpServletRequest r,HttpServletResponse s,FilterChain chain) throws ServletException,IOException {
        boolean login=r.getServletPath().equals(TOKEN);
        try { if(login) limiter.ip(r.getRemoteAddr()); else limiter.registration(r.getRemoteAddr()); }
        catch(LoginRateLimiter.LimitExceeded e) {
            s.setStatus(429);s.setContentType("application/json");s.setHeader("Retry-After",Long.toString(e.retryAfter()));s.setHeader("Cache-Control","no-store");
            var error=login?new ApiError(429,"LOGIN_RATE_LIMITED","Vượt giới hạn đăng nhập.",r.getRequestURI())
                           :new ApiError(429,"REGISTER_RATE_LIMITED","Vượt giới hạn đăng ký.",r.getRequestURI());
            json.writeValue(s.getOutputStream(),error);return;
        }
        catch(DataAccessException e) {
            // Bộ đếm dùng chung (Redis) không phản hồi: từ chối tạm thời thay vì bỏ qua giới hạn.
            s.setStatus(503);s.setContentType("application/json");s.setHeader("Retry-After","1");s.setHeader("Cache-Control","no-store");
            json.writeValue(s.getOutputStream(),new ApiError(503,"SERVICE_UNAVAILABLE","Hệ thống đang quá tải, vui lòng thử lại sau.",r.getRequestURI()));return;
        }
        chain.doFilter(r,s);
    }
}
