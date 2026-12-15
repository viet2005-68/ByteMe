package org.example.dto;

import java.time.Instant;
import java.util.Objects;

/** Refresh token vừa cấp: giá trị gốc chỉ có ở đây và trong response, DB chỉ giữ SHA-256. */
public record RefreshToken(String value, long expiresIn, Instant expiresAt) {
    public RefreshToken {
        if (value == null || value.isBlank() || expiresIn <= 0) throw new IllegalArgumentException("Refresh token không hợp lệ");
        Objects.requireNonNull(expiresAt, "expiresAt");
    }
    @Override public String toString() { return "RefreshToken[REDACTED]"; }
}
