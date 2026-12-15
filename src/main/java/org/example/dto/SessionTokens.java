package org.example.dto;

import java.util.Objects;

/** Kết quả đăng nhập hoặc refresh: access token, refresh token mới và tài khoản. */
public record SessionTokens(AccessToken access, RefreshToken refresh, AccountRecord user) {
    public SessionTokens {
        Objects.requireNonNull(access, "access");
        Objects.requireNonNull(refresh, "refresh");
        Objects.requireNonNull(user, "user");
    }
    @Override public String toString() { return "SessionTokens[REDACTED]"; }
}
