package org.example.platform.security;

import java.util.List;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;

/**
 * Bộ đếm login dùng chung giữa nhiều instance backend. Mỗi key là một cửa sổ cố định: lần đầu INCR
 * thì đặt EXPIRE bằng độ dài cửa sổ; vượt quota thì trả TTL còn lại làm Retry-After. Script Lua chạy
 * nguyên tử trên Redis nên hai instance không thể cùng vượt quota.
 */
public final class RedisLoginStore implements LoginRateLimiter.Store {
    private static final RedisScript<Long> TAKE = RedisScript.of("""
            local count = redis.call('INCR', KEYS[1])
            if count == 1 then redis.call('EXPIRE', KEYS[1], ARGV[2]) end
            if count > tonumber(ARGV[1]) then
              local ttl = redis.call('TTL', KEYS[1])
              if ttl < 1 then
                redis.call('EXPIRE', KEYS[1], ARGV[2])
                ttl = tonumber(ARGV[2])
              end
              return ttl
            end
            return 0
            """, Long.class);
    private static final RedisScript<Long> PEEK = RedisScript.of("""
            local count = tonumber(redis.call('GET', KEYS[1]) or '0')
            if count < tonumber(ARGV[1]) then return 0 end
            local ttl = redis.call('TTL', KEYS[1])
            if ttl < 1 then return 1 end
            return ttl
            """, Long.class);

    private final StringRedisTemplate redis;
    private final String prefix;

    public RedisLoginStore(StringRedisTemplate redis, String prefix) {
        this.redis = redis;
        this.prefix = prefix;
    }

    @Override public long take(String key, int limit, long window, long now) {
        Long retry = redis.execute(TAKE, List.of(prefix + key), Integer.toString(limit), Long.toString(window));
        return retry == null ? 0 : retry;
    }

    @Override public long peek(String key, int limit, long window, long now) {
        Long retry = redis.execute(PEEK, List.of(prefix + key), Integer.toString(limit));
        return retry == null ? 0 : retry;
    }

    @Override public void reset(String key) {
        redis.delete(prefix + key);
    }
}
