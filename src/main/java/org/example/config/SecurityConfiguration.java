package org.example.config;
import java.util.List;
import org.springframework.http.HttpMethod;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.context.annotation.*;
import org.springframework.core.annotation.Order;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.security.oauth2.server.resource.web.authentication.BearerTokenAuthenticationFilter;
import org.springframework.beans.factory.ObjectProvider;
import org.example.platform.security.*;
import org.example.common.ApiError;
import org.example.shared.api.Role;
import org.example.shared.api.AuthenticatedUser;
@Configuration
public class SecurityConfiguration {
    /**
     * SEC-02: CSP cho mọi response. API JSON không cần tải gì; Swagger UI (chỉ bật ngoài profile prod)
     * chỉ tải script/style/ảnh từ chính origin. Không dùng 'unsafe-inline' cho script hay thẻ style;
     * Swagger UI đặt style inline trên thuộc tính phần tử nên chỉ mở style-src-attr, và chèn đúng một
     * thẻ style cố định trong swagger-ui-bundle.js nên cho phép theo hash của thẻ đó (đổi webjar thì
     * kiểm tra lại hash trong console trình duyệt).
     */
    static final String CONTENT_SECURITY_POLICY = String.join("; ",
        "default-src 'none'", "script-src 'self'", "style-src 'self' 'sha256-RL3ie0nH+Lzz2YNqQN83mnU0J1ot4QL7b99vMdIX99w='", "style-src-attr 'unsafe-inline'",
        "img-src 'self' data:", "font-src 'self'", "connect-src 'self'", "manifest-src 'self'",
        "form-action 'self'", "base-uri 'self'", "frame-ancestors 'none'");
    private static void headers(HttpSecurity http) throws Exception {
        http.headers(h->h.contentSecurityPolicy(csp->csp.policyDirectives(CONTENT_SECURITY_POLICY)));
    }
    @Bean @Order(1) SecurityFilterChain publicAuth(HttpSecurity http,LoginRateLimiter limiter,ObjectMapper json) throws Exception {
        headers(http);
        return http.securityMatcher("/api/auth/register","/api/auth/token","/api/auth/refresh","/api/auth/logout")
          .csrf(csrf->csrf.disable()).sessionManagement(s->s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
          .authorizeHttpRequests(auth->auth.anyRequest().permitAll())
          .addFilterBefore(new LoginIpFilter(limiter,json),UsernamePasswordAuthenticationFilter.class).build();
    }
    @Bean @Order(2) SecurityFilterChain protectedApi(HttpSecurity http,ObjectMapper json,ObjectProvider<ApiRateLimiter> rateLimits) throws Exception {
        headers(http);
        // Sau xác thực JWT để đếm theo tài khoản; tắt bằng byteme.rate-limit.enabled=false (khi đo tải).
        rateLimits.ifAvailable(limiter->http.addFilterAfter(new ApiRateLimitFilter(limiter,json),BearerTokenAuthenticationFilter.class));
        return http.csrf(csrf->csrf.disable()).sessionManagement(s->s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
          .authorizeHttpRequests(auth->auth
              // Pha 2 (ADR-01): metrics chỉ cho tiến trình trên cùng máy (bộ benchmark), không mở ra ngoài.
              .requestMatchers("/actuator/prometheus").access((authentication, context) ->
                  new org.springframework.security.authorization.AuthorizationDecision(isLoopback(context.getRequest().getRemoteAddr())))
              .requestMatchers("/error", "/openapi.yaml","/swagger-ui.html","/swagger-ui/**", "/v3/api-docs/swagger-config", "/actuator/health", "/actuator/health/**").permitAll()
              .requestMatchers(HttpMethod.GET, "/api/foods", "/api/foods/**").permitAll()
              .requestMatchers(HttpMethod.POST, "/api/foods").hasRole("ADMIN")
              .requestMatchers(HttpMethod.PUT, "/api/foods/*").hasRole("ADMIN")
              .requestMatchers(HttpMethod.DELETE, "/api/foods/*").hasRole("ADMIN")
              .requestMatchers(HttpMethod.GET, "/api/flash-sales").permitAll()
              .requestMatchers(HttpMethod.POST, "/api/flash-sales").hasRole("ADMIN")
              .requestMatchers(HttpMethod.POST, "/api/flash-sales/*/order-requests").hasRole("CUSTOMER")
              .requestMatchers(HttpMethod.GET, "/api/flash-sale-order-requests/*").hasRole("CUSTOMER")
              .requestMatchers(HttpMethod.GET, "/api/notifications").hasRole("CUSTOMER")
              .requestMatchers(HttpMethod.PUT, "/api/notifications/*/read").hasRole("CUSTOMER")
              .requestMatchers(HttpMethod.GET, "/api/reports/sales/daily").hasRole("ADMIN")
              .requestMatchers("/api/cart", "/api/cart/**").hasRole("CUSTOMER")
              .requestMatchers(HttpMethod.POST, "/api/orders").hasRole("CUSTOMER")
              .requestMatchers(HttpMethod.DELETE, "/api/orders/*").hasRole("CUSTOMER")
              .requestMatchers(HttpMethod.POST, "/api/orders/*/confirm").hasRole("EMPLOYEE")
              .requestMatchers(HttpMethod.PUT, "/api/orders/*/status").hasRole("EMPLOYEE")
              .requestMatchers(HttpMethod.GET, "/api/orders", "/api/orders/**").hasAnyRole("CUSTOMER", "EMPLOYEE")
              .anyRequest().authenticated())
          .oauth2ResourceServer(resource->resource.jwt(jwt->jwt.jwtAuthenticationConverter(token->{
              Role role=Role.valueOf(token.getClaimAsString("role"));
              return UsernamePasswordAuthenticationToken.authenticated(new AuthenticatedUser(token.getSubject(),role),"",
                  List.of(new SimpleGrantedAuthority("ROLE_"+role.name())));
          })).authenticationEntryPoint((r,s,e)->{
              s.setStatus(401);s.setContentType("application/json");s.setHeader("WWW-Authenticate","Bearer");s.setHeader("Cache-Control","no-store");
              json.writeValue(s.getOutputStream(),new ApiError(401,"UNAUTHENTICATED","Cần token hợp lệ.",r.getRequestURI()));
          }).accessDeniedHandler((r,s,e)->{
              s.setStatus(403);s.setContentType("application/json");s.setHeader("Cache-Control","no-store");
              json.writeValue(s.getOutputStream(),new ApiError(403,"FORBIDDEN","Không có quyền truy cập.",r.getRequestURI()));
          })).build();
    }

    // Tomcat luôn trả địa chỉ IP dạng chuỗi số (không tra DNS).
    static boolean isLoopback(String address) {
        return address != null && (address.startsWith("127.") || address.equals("::1")
                || address.equals("0:0:0:0:0:0:0:1"));
    }
}
