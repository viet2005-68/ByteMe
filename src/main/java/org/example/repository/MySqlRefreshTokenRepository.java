package org.example.repository;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
public class MySqlRefreshTokenRepository implements RefreshTokenRepository {
    private final JdbcTemplate jdbc;

    public MySqlRefreshTokenRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void insert(String tokenHash, String familyId, long userId, Instant familyStartedAt, Instant expiresAt, Instant now) {
        jdbc.update("""
                INSERT INTO refresh_tokens (token_hash, family_id, user_id, family_started_at, expires_at, created_at)
                VALUES (?, ?, ?, ?, ?, ?)
                """, tokenHash, familyId, userId, utc(familyStartedAt), utc(expiresAt), utc(now));
    }

    @Override
    public Optional<Consumed> consume(String tokenHash, Instant now) {
        int updated = jdbc.update("""
                UPDATE refresh_tokens SET used_at = ?
                WHERE token_hash = ? AND used_at IS NULL AND revoked_at IS NULL AND expires_at > ?
                """, utc(now), tokenHash, utc(now));
        if (updated == 0) return Optional.empty();
        return jdbc.query("SELECT user_id, family_id, family_started_at FROM refresh_tokens WHERE token_hash = ?",
                (rs, row) -> new Consumed(rs.getLong("user_id"), rs.getString("family_id"),
                        rs.getObject("family_started_at", LocalDateTime.class).toInstant(ZoneOffset.UTC)),
                tokenHash).stream().findFirst();
    }

    @Override
    public Optional<State> find(String tokenHash) {
        return jdbc.query("SELECT family_id, used_at, revoked_at FROM refresh_tokens WHERE token_hash = ?",
                (rs, row) -> new State(rs.getString("family_id"), rs.getObject("used_at") != null,
                        rs.getObject("revoked_at") != null),
                tokenHash).stream().findFirst();
    }

    @Override
    public int revokeFamily(String familyId, Instant now) {
        return jdbc.update("UPDATE refresh_tokens SET revoked_at = ? WHERE family_id = ? AND revoked_at IS NULL",
                utc(now), familyId);
    }

    @Override
    @Transactional
    public int deleteExpired(Instant before, int limit) {
        return jdbc.update("DELETE FROM refresh_tokens WHERE expires_at < ? LIMIT ?", utc(before), limit);
    }

    private static LocalDateTime utc(Instant instant) {
        return LocalDateTime.ofInstant(instant, ZoneOffset.UTC);
    }
}
