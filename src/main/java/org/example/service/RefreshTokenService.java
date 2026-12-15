package org.example.service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.HexFormat;
import java.util.UUID;
import java.util.regex.Pattern;
import org.example.dto.AccountRecord;
import org.example.dto.LoginResult;
import org.example.dto.RefreshToken;
import org.example.dto.SessionTokens;
import org.example.entity.AccountStatus;
import org.example.repository.AccountRepository;
import org.example.repository.RefreshTokenRepository;
import org.example.shared.api.AuthenticatedUser;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Refresh token (pha 2): client đăng nhập bằng mật khẩu một lần, sau đó gia hạn access token bằng refresh token.
 * Gia hạn chỉ tốn một SHA-256 và vài câu SQL theo khóa chính, không chạy BCrypt.
 *
 * <ul>
 *   <li>Token là 256 bit ngẫu nhiên; DB chỉ lưu SHA-256 nên lộ bảng không dùng được token.</li>
 *   <li>Xoay vòng: mỗi lần refresh đánh dấu token cũ đã dùng và cấp token mới trong cùng họ.</li>
 *   <li>Phát hiện dùng lại: token đã dùng hoặc đã thu hồi bị gửi lại thì thu hồi cả họ, vì chỉ có thể là
 *       token bị lộ hoặc client gửi trùng. Người dùng thật phải đăng nhập lại.</li>
 *   <li>Mỗi token sống {@code auth.refresh.ttl}; cả họ không sống quá {@code auth.refresh.max-lifetime}
 *       tính từ lần đăng nhập bằng mật khẩu.</li>
 *   <li>Mỗi lần refresh kiểm tra lại trạng thái tài khoản: không còn ACTIVE thì thu hồi cả họ.</li>
 * </ul>
 */
@Service
public class RefreshTokenService {
    private static final Pattern FORMAT = Pattern.compile("[A-Za-z0-9_-]{43}");
    private static final SecureRandom RANDOM = new SecureRandom();

    private final RefreshTokenRepository tokens;
    private final AccountRepository accounts;
    private final TokenIssuer access;
    private final Clock clock;
    private final Duration ttl;
    private final Duration maxLifetime;

    public RefreshTokenService(RefreshTokenRepository tokens, AccountRepository accounts, TokenIssuer access, Clock clock,
                               @Value("${auth.refresh.ttl:14d}") Duration ttl,
                               @Value("${auth.refresh.max-lifetime:30d}") Duration maxLifetime) {
        if (ttl.isNegative() || ttl.isZero() || maxLifetime.compareTo(ttl) < 0)
            throw new IllegalArgumentException("auth.refresh.ttl phải dương và không lớn hơn max-lifetime");
        this.tokens = tokens;
        this.accounts = accounts;
        this.access = access;
        this.clock = clock;
        this.ttl = ttl;
        this.maxLifetime = maxLifetime;
    }

    /** Mở họ token mới sau khi đăng nhập bằng mật khẩu thành công. */
    @Transactional
    public SessionTokens start(LoginResult login) {
        Instant now = now();
        RefreshToken refresh = issue(UUID.randomUUID().toString(), userId(login.user()), now, now);
        return new SessionTokens(login.token(), refresh, login.user());
    }

    /** Đổi refresh token lấy access token và refresh token mới. Thất bại thì 401 INVALID_REFRESH_TOKEN. */
    @Transactional(noRollbackFor = AuthFailure.class)
    public SessionTokens refresh(String rawToken) {
        String hash = hashOrReject(rawToken);
        Instant now = now();
        var consumed = tokens.consume(hash, now);
        if (consumed.isEmpty()) {
            // Token đã dùng hoặc đã thu hồi: thu hồi cả họ (commit dù ném lỗi, nhờ noRollbackFor).
            tokens.find(hash).filter(s -> s.used() || s.revoked()).ifPresent(s -> tokens.revokeFamily(s.familyId(), now));
            throw invalid();
        }
        var family = consumed.get();
        AccountRecord user = accounts.findById(family.userId()).orElseThrow(RefreshTokenService::invalid);
        if (user.status() != AccountStatus.ACTIVE) {
            tokens.revokeFamily(family.familyId(), now);
            throw new AuthFailure("ACCOUNT_NOT_ACTIVE", "Tài khoản không hoạt động.");
        }
        RefreshToken refresh = issue(family.familyId(), family.userId(), family.familyStartedAt(), now);
        return new SessionTokens(access.issue(new AuthenticatedUser(user.id(), user.role())), refresh, user);
    }

    /** Đăng xuất: thu hồi cả họ của token. Token lạ hoặc sai định dạng cũng coi như thành công. */
    @Transactional
    public void revoke(String rawToken) {
        if (rawToken == null || !FORMAT.matcher(rawToken).matches()) return;
        Instant now = now();
        tokens.find(sha256(rawToken)).ifPresent(s -> tokens.revokeFamily(s.familyId(), now));
    }

    /** Dọn token đã hết hạn quá một ngày. */
    public int purgeExpired(int limit) {
        return tokens.deleteExpired(now().minus(Duration.ofDays(1)), limit);
    }

    private RefreshToken issue(String familyId, long userId, Instant familyStartedAt, Instant now) {
        Instant familyEnd = familyStartedAt.plus(maxLifetime);
        Instant expiresAt = now.plus(ttl).isBefore(familyEnd) ? now.plus(ttl) : familyEnd;
        if (!expiresAt.isAfter(now)) throw invalid();
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        String value = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        tokens.insert(sha256(value), familyId, userId, familyStartedAt, expiresAt, now);
        return new RefreshToken(value, Math.max(1, Duration.between(now, expiresAt).toSeconds()), expiresAt);
    }

    private static String hashOrReject(String rawToken) {
        if (rawToken == null || !FORMAT.matcher(rawToken).matches()) throw invalid();
        return sha256(rawToken);
    }

    private static String sha256(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.US_ASCII)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 không khả dụng", e);
        }
    }

    private static long userId(AccountRecord user) {
        return Long.parseLong(user.id());
    }

    private static AuthFailure invalid() {
        return new AuthFailure("INVALID_REFRESH_TOKEN", "Refresh token không hợp lệ hoặc đã hết hạn.");
    }

    private Instant now() {
        return clock.instant().truncatedTo(ChronoUnit.MICROS);
    }
}
