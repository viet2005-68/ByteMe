package org.example.repository;

import java.time.Instant;
import java.util.Optional;

/** Lưu refresh token theo SHA-256. Mọi phương thức ghi chạy trong transaction của service gọi. */
public interface RefreshTokenRepository {
    /** Token vừa được đánh dấu đã dùng: người sở hữu, họ token và thời điểm họ bắt đầu. */
    record Consumed(long userId, String familyId, Instant familyStartedAt) {}

    /** Trạng thái của một token, dùng khi refresh thất bại để phát hiện token bị dùng lại. */
    record State(String familyId, boolean used, boolean revoked) {}

    void insert(String tokenHash, String familyId, long userId, Instant familyStartedAt, Instant expiresAt, Instant now);

    /** Đánh dấu đã dùng nếu token còn hiệu lực (chưa dùng, chưa thu hồi, chưa hết hạn). Nguyên tử: chỉ một request thắng. */
    Optional<Consumed> consume(String tokenHash, Instant now);

    Optional<State> find(String tokenHash);

    int revokeFamily(String familyId, Instant now);

    /** Xóa tối đa {@code limit} token hết hạn trước {@code before}. */
    int deleteExpired(Instant before, int limit);
}
