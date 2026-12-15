package org.example.platform.security;

import java.time.Duration;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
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
 *
 * <p>Phép băm chạy trên {@code concurrency} platform thread riêng, không chạy trên virtual thread của request.
 * BCrypt tính liên tục khoảng 70 ms không nhả CPU, mà virtual thread chỉ nhả carrier khi chờ I/O hoặc khóa;
 * chạy thẳng trên virtual thread thì mỗi phép băm chiếm trọn một carrier (JVM chỉ có một carrier mỗi vCPU),
 * và các request đọc thực đơn phải chờ tới khi phép băm xong. Đưa sang platform thread thì virtual thread
 * của request chỉ chờ kết quả (nhả carrier), còn CPU được hệ điều hành chia theo lát thời gian giữa luồng
 * băm và carrier. Đo local 4 vCPU, 100 luồng dò mật khẩu cùng 100 luồng duyệt thực đơn, 4 permit:
 * browse P95 từ 8.975 ms (băm trên virtual thread) còn 522 ms.
 */
public final class HashingBulkhead implements AutoCloseable {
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
    private final ExecutorService workers;

    public HashingBulkhead(int concurrency, int queue, Duration maxWait) {
        if (concurrency <= 0 || queue < 0 || maxWait.isNegative()) throw new IllegalArgumentException("Cấu hình bulkhead không hợp lệ");
        this.concurrency = concurrency;
        this.queue = queue;
        this.permits = new Semaphore(concurrency, true);
        this.maxWaitNanos = maxWait.toNanos();
        this.workers = Executors.newFixedThreadPool(concurrency, Thread.ofPlatform().name("bcrypt-", 1).daemon(true).factory());
    }

    public <T> T call(Supplier<T> work) {
        if (!permits.tryAcquire()) acquireQueued();
        try {
            return await(workers.submit(work::get));
        } finally {
            permits.release();
        }
    }

    /**
     * Chờ phép băm xong. Không bỏ dở khi bị interrupt: phép băm vẫn đang chạy trên luồng băm, nhả permit sớm
     * thì số phép băm thực tế vượt {@code concurrency}.
     */
    private static <T> T await(Future<T> result) {
        boolean interrupted = false;
        try {
            while (true) {
                try {
                    return result.get();
                } catch (InterruptedException e) {
                    interrupted = true;
                } catch (ExecutionException e) {
                    if (e.getCause() instanceof RuntimeException runtime) throw runtime;
                    if (e.getCause() instanceof Error error) throw error;
                    throw new IllegalStateException(e.getCause());
                }
            }
        } finally {
            if (interrupted) Thread.currentThread().interrupt();
        }
    }

    @Override public void close() {
        workers.shutdownNow();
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
