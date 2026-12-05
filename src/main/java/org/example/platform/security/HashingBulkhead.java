package org.example.platform.security;

import java.time.Duration;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.Supplier;

/**
 * Bulkhead cho phép băm mật khẩu: tối đa {@code concurrency} phép BCrypt chạy song song, tối đa
 * {@code queue} request chờ phía sau, mỗi request chờ không quá {@code maxWait}. Vượt hàng đợi hoặc
 * chờ quá lâu thì ném {@link Rejected} ngay để controller trả 503 + Retry-After thay vì giữ kết nối.
 *
 * <p>Mục đích: bão login không chiếm hết vCPU mà luồng đọc thực đơn và MySQL cũng cần. Tomcat chạy
 * virtual thread nên không có thread pool nào tự giới hạn số phép băm; Semaphore là giới hạn duy nhất.
 */
public final class HashingBulkhead {
    public static final class Rejected extends RuntimeException {
        private final long retryAfter;
        public Rejected(long retryAfter) { super("LOGIN_BUSY", null, false, false); this.retryAfter = retryAfter; }
        public long retryAfter() { return retryAfter; }
    }

    private final Semaphore permits;
    private final int concurrency, queue;
    private final long maxWaitNanos;
    private final AtomicInteger waiting = new AtomicInteger();
    private final LongAdder rejected = new LongAdder();

    public HashingBulkhead(int concurrency, int queue, Duration maxWait) {
        if (concurrency <= 0 || queue < 0 || maxWait.isNegative()) throw new IllegalArgumentException("Cấu hình bulkhead không hợp lệ");
        this.concurrency = concurrency;
        this.queue = queue;
        this.permits = new Semaphore(concurrency, true);
        this.maxWaitNanos = maxWait.toNanos();
    }

    public <T> T call(Supplier<T> work) {
        if (!permits.tryAcquire()) acquireQueued();
        try {
            return work.get();
        } finally {
            permits.release();
        }
    }

    private void acquireQueued() {
        if (waiting.incrementAndGet() > queue) {
            waiting.decrementAndGet();
            throw reject();
        }
        try {
            if (!permits.tryAcquire(maxWaitNanos, TimeUnit.NANOSECONDS)) throw reject();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw reject();
        } finally {
            waiting.decrementAndGet();
        }
    }

    private Rejected reject() {
        rejected.increment();
        return new Rejected(1);
    }

    public int concurrency() { return concurrency; }
    public int queue() { return queue; }
    public int active() { return concurrency - permits.availablePermits(); }
    public int waiting() { return waiting.get(); }
    public long rejectedCount() { return rejected.sum(); }
}
