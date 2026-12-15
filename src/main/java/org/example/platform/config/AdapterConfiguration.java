package org.example.platform.config;
import java.nio.file.*;
import java.security.*;
import java.security.interfaces.*;
import java.security.spec.*;
import java.time.Clock;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.Set;
import com.nimbusds.jose.jwk.RSAKey;
import io.micrometer.core.instrument.FunctionCounter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.*;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.security.oauth2.jwt.*;
import org.springframework.security.oauth2.core.*;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.example.dto.*;
import org.example.repository.AccountRepository;
import org.example.service.*;
import org.example.platform.security.*;
@Configuration
public class AdapterConfiguration {
    @Bean Clock clock() { return Clock.systemUTC(); }
    @Bean HashingBulkhead hashingBulkhead(@Value("${auth.login.hash-concurrency}") int concurrency,
         @Value("${auth.login.hash-queue}") int queue,@Value("${auth.login.hash-max-wait}") Duration maxWait,
         ObjectProvider<MeterRegistry> meters) {
        // <= 0: tự tính = số vCPU. Phép băm chạy trên platform thread riêng nên hệ điều hành chia CPU công bằng
        // với carrier của virtual thread; luồng đọc thực đơn không bị chặn dù số permit bằng số vCPU (ADR-04).
        int permits=concurrency>0?concurrency:Math.max(1,Runtime.getRuntime().availableProcessors());
        int waiting=queue>=0?queue:permits*16;
        var bulkhead=new HashingBulkhead(permits,waiting,maxWait);
        meters.ifAvailable(registry->{
            Gauge.builder("byteme.login.hash.active",bulkhead,HashingBulkhead::active).description("Số phép băm BCrypt đang chạy").register(registry);
            Gauge.builder("byteme.login.hash.waiting",bulkhead,HashingBulkhead::waiting).description("Số request chờ permit băm").register(registry);
            FunctionCounter.builder("byteme.login.hash.rejected",bulkhead,HashingBulkhead::rejectedCount).description("Số request bị trả 503 do bulkhead đầy").register(registry);
        });
        return bulkhead;
    }
    @Bean io.micrometer.core.instrument.binder.MeterBinder joinedMetrics(org.example.service.CheckoutAdmission admission) {
        return registry -> FunctionCounter.builder("byteme.checkout.joined", admission, c -> c.joinedCount())
                .register(registry);
    }

    // Pha 2 (ADR-07): số đo của bộ đặt đơn theo lô.
    @Bean io.micrometer.core.instrument.binder.MeterBinder checkoutBatchingMetrics(org.example.service.CheckoutCoordinator checkout) {
        return registry -> {
            Gauge.builder("byteme.orders.batching.queued", checkout, c -> c.queued()).description("Số yêu cầu đặt đơn đang chờ trong hàng").register(registry);
            FunctionCounter.builder("byteme.orders.batching.batches", checkout, c -> c.batchCount()).description("Số lô (>= 2 đơn) đã COMMIT").register(registry);
            FunctionCounter.builder("byteme.orders.batching.orders", checkout, c -> c.batchedOrderCount()).description("Số đơn được đặt trong các lô").register(registry);
            FunctionCounter.builder("byteme.orders.batching.fallbacks", checkout, c -> c.fallbackCount()).description("Số lô phải đặt lại từng đơn").register(registry);
            FunctionCounter.builder("byteme.orders.batching.rejected", checkout, c -> c.rejectedCount()).description("Số yêu cầu bị trả 503 (hàng đợi đầy/chờ quá lâu)").register(registry);
        };
    }
    // Pha 2 (ADR-06): Cache(Bulkhead(BCrypt)). Lần đăng nhập khớp cache kết quả xác thực đúng không phải
    // xếp hàng chờ permit băm; lần không khớp mới đi qua bulkhead. TTL = 0 tắt cache.
    @Bean PasswordHasher passwordHasher(HashingBulkhead bulkhead,
            @Value("${auth.login.verified-cache-ttl:5m}") Duration ttl,
            @Value("${auth.login.verified-cache-max-entries:10000}") int maxEntries,
            ObjectProvider<MeterRegistry> meters) {
        PasswordHasher guarded = new BulkheadPasswordHasher(new BCryptPasswordHasher(), bulkhead);
        if (ttl.isZero() || ttl.isNegative()) return guarded;
        return new VerifiedCredentialCache(guarded, ttl, maxEntries, meters.getIfAvailable());
    }
    @Bean RSAKey rsaKey(@Value("${auth.private-key-file}") String privateFile,@Value("${auth.public-key-file}") String publicFile) throws Exception {
        var factory=KeyFactory.getInstance("RSA");
        var pub=(RSAPublicKey)factory.generatePublic(new X509EncodedKeySpec(pem(publicFile)));
        var priv=(RSAPrivateKey)factory.generatePrivate(new PKCS8EncodedKeySpec(pem(privateFile)));
        if(!pub.getModulus().equals(priv.getModulus())) throw new IllegalArgumentException("Cặp khóa RSA không khớp");
        return new RSAKey.Builder(pub).privateKey(priv).build();
    }
    private static byte[] pem(String file) throws Exception {
        return Base64.getDecoder().decode(Files.readString(Path.of(file)).replaceAll("-----[^\\n]+-----","").replaceAll("\\s",""));
    }
    @Bean TokenIssuer tokenIssuer(RSAKey key,Clock clock,@Value("${auth.ttl-seconds}") long ttl) {
        return new LocalRsaTokenIssuer(key,clock,ttl);
    }
    @Bean JwtDecoder jwtDecoder(RSAKey key,Clock clock) throws Exception {
        var decoder=NimbusJwtDecoder.withPublicKey(key.toRSAPublicKey()).signatureAlgorithm(SignatureAlgorithm.RS256).build();
        decoder.setJwtValidator(jwt->{
            try {
                var issued=jwt.getIssuedAt();var expiry=jwt.getExpiresAt();var now=clock.instant();
                if(issued==null || expiry==null || issued.isAfter(now) || !expiry.isAfter(issued) || !now.isBefore(expiry)
                   || jwt.getSubject()==null || jwt.getSubject().isBlank()
                   || !LocalRsaTokenIssuer.ISSUER.equals(jwt.getClaimAsString("iss"))
                   || !jwt.getAudience().contains(LocalRsaTokenIssuer.AUDIENCE)
                   || (jwt.getNotBefore()!=null && now.isBefore(jwt.getNotBefore()))) throw new IllegalArgumentException();
                org.example.shared.api.Role.valueOf(jwt.getClaimAsString("role"));
                return OAuth2TokenValidatorResult.success();
            } catch(RuntimeException e) { return OAuth2TokenValidatorResult.failure(new OAuth2Error("invalid_token","JWT không hợp lệ",null)); }
        });return decoder;
    }
    // redis: nhiều instance sau load balancer dùng chung bộ đếm; memory: một instance (mặc định).
    // Rate limiter đăng nhập/đăng ký và rate limiter API dùng chung bộ đếm này, key có tiền tố riêng.
    @Bean LoginRateLimiter.Store rateLimitStore(@Value("${auth.login.store}") String store,ObjectProvider<StringRedisTemplate> redis) {
        return switch(store) {
            case "memory" -> new InMemoryLoginStore();
            case "redis" -> new RedisLoginStore(redis.getObject(),"byteme:login:");
            default -> throw new IllegalArgumentException("auth.login.store phải là memory hoặc redis");
        };
    }
    @Bean LoginRateLimiter loginRateLimiter(Clock clock,LoginRateLimiter.Store store,@Value("${auth.login.email-limit}") int email,
         @Value("${auth.login.email-global-limit}") int emailGlobal,
         @Value("${auth.login.ip-limit}") int ip,@Value("${auth.login.window-seconds}") long window,
         @Value("${auth.register.ip-limit}") int register,@Value("${auth.register.window-seconds}") long registerWindow) {
        return new LoginRateLimiter(clock,store,email,emailGlobal,ip,window,register,registerWindow);
    }
    @Bean @ConditionalOnProperty(prefix="byteme.rate-limit",name="enabled",havingValue="true",matchIfMissing=true)
    ApiRateLimiter apiRateLimiter(Clock clock,LoginRateLimiter.Store store,
         @Value("${byteme.rate-limit.window-seconds:60}") long window,
         @Value("${byteme.rate-limit.checkout:10}") int checkout,@Value("${byteme.rate-limit.cart-write:60}") int cartWrite,
         @Value("${byteme.rate-limit.order-read:120}") int orderRead,@Value("${byteme.rate-limit.search:60}") int search) {
        // Quota tính trên mỗi cửa sổ window-seconds.
        return new ApiRateLimiter(clock,store,window,List.of(
            new ApiRateLimiter.Rule("checkout",ApiRateLimiter.Subject.USER,checkout,Set.of("POST"),"/api/orders",false),
            new ApiRateLimiter.Rule("cart-write",ApiRateLimiter.Subject.USER,cartWrite,Set.of("POST","PUT","DELETE"),"/api/cart",true),
            new ApiRateLimiter.Rule("order-read",ApiRateLimiter.Subject.USER,orderRead,Set.of("GET"),"/api/orders",true),
            new ApiRateLimiter.Rule("search",ApiRateLimiter.Subject.IP,search,Set.of("GET"),"/api/foods/search",false)));
    }
}
