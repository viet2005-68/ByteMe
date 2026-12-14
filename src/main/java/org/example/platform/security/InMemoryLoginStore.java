package org.example.platform.security;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Bộ đếm login trong bộ nhớ của một instance.
 *
 * <p>Pha 1 dùng một {@code synchronized} toàn cục trên {@code HashMap}: mọi request login xếp hàng qua
 * một khóa, và lượt dọn rác quét cả map trong khóa đó. Ở đây mỗi key được cập nhật nguyên tử bằng
 * {@link ConcurrentHashMap#compute}, nên hai key khác nhau không chặn nhau. Dọn rác chỉ do một luồng
 * thắng CAS trên {@code nextCleanup} thực hiện, và {@code removeIf} của ConcurrentHashMap xóa có điều
 * kiện theo giá trị nên không xóa nhầm bucket vừa được luồng khác làm mới.
 */
public final class InMemoryLoginStore implements LoginRateLimiter.Store {
    static final int MAX_KEYS = 100_000;

    /** {@code count > limit} nghĩa là lượt này bị từ chối; count không tăng quá {@code limit + 1}. */
    private record Bucket(long start, int count) {}

    private final ConcurrentHashMap<String, Bucket> buckets = new ConcurrentHashMap<>();
    private final AtomicLong nextCleanup = new AtomicLong();

    @Override public long take(String key, int limit, long window, long now) {
        cleanupIfDue(now, window);
        // Chặn map phình vô hạn khi bị rải key mới; key đã có vẫn được xử lý bình thường.
        if (buckets.size() >= MAX_KEYS && !buckets.containsKey(key)) return window;
        Bucket b = buckets.compute(key, (k, old) -> {
            if (old == null || now >= old.start() + window) return new Bucket(now, 1);
            if (old.count() > limit) return old;
            return new Bucket(old.start(), old.count() + 1);
        });
        return b.count() > limit ? Math.max(1, b.start() + window - now) : 0;
    }

    @Override public long peek(String key, int limit, long window, long now) {
        Bucket b = buckets.get(key);
        if (b == null || now >= b.start() + window || b.count() < limit) return 0;
        return Math.max(1, b.start() + window - now);
    }

    @Override public void reset(String key) { buckets.remove(key); }

    private void cleanupIfDue(long now, long window) {
        long due = nextCleanup.get();
        if (now < due || !nextCleanup.compareAndSet(due, now + window)) return;
        buckets.entrySet().removeIf(e -> now >= e.getValue().start() + window);
    }

    int size() { return buckets.size(); }
}
