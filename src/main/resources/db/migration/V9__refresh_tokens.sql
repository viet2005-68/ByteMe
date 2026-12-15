-- Pha 2: refresh token (xoay vòng, phát hiện dùng lại). Chỉ lưu SHA-256 của token, không lưu token gốc.
-- Mỗi lần đăng nhập mở một "họ" (family_id); mỗi lần refresh đánh dấu token cũ đã dùng và cấp token mới
-- cùng họ. Token đã dùng hoặc đã thu hồi mà bị gửi lại thì thu hồi cả họ (dấu hiệu token bị lộ).
CREATE TABLE IF NOT EXISTS refresh_tokens (
    token_hash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    family_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    user_id BIGINT NOT NULL,
    family_started_at DATETIME(6) NOT NULL,
    expires_at DATETIME(6) NOT NULL,
    created_at DATETIME(6) NOT NULL,
    used_at DATETIME(6) NULL,
    revoked_at DATETIME(6) NULL,
    PRIMARY KEY (token_hash),
    KEY ix_refresh_tokens_family (family_id),
    KEY ix_refresh_tokens_user (user_id),
    KEY ix_refresh_tokens_expires (expires_at),
    CONSTRAINT fk_refresh_tokens_user FOREIGN KEY (user_id) REFERENCES users (id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_as_ci;
