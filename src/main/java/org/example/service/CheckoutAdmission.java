package org.example.service;

import org.example.common.CheckoutBusyException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.example.dto.CreateOrderRequest;
import org.example.dto.OrderDto;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.atomic.LongAdder;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

/** Limits checkout requests before they start their database transaction. Limits are per instance. */
@Component
public class CheckoutAdmission {
    private final Semaphore permits;
    private final int queueLimit;
    private final long waitNanos;
    private final AtomicInteger waiting = new AtomicInteger();

    public CheckoutAdmission(@Value("${byteme.checkout.max-concurrency:32}") int concurrency,
                             @Value("${byteme.checkout.queue-size:500}") int queueLimit,
                             @Value("${byteme.checkout.max-wait:4s}") Duration maxWait) {
        if (concurrency < 1 || queueLimit < 0 || maxWait.isNegative())
            throw new IllegalArgumentException("Invalid checkout admission settings");
        this.permits = new Semaphore(concurrency, true);
        this.queueLimit = queueLimit;
        this.waitNanos = maxWait.toNanos();
    }

    // Share only identical concurrent requests. The database remains authoritative
    // for retries, mismatched payloads and requests reaching different instances.
    private record Flight(long customerId, String key, CreateOrderRequest request) {}
    private final ConcurrentHashMap<Flight, CompletableFuture<OrderDto>> pending = new ConcurrentHashMap<>();
    private final LongAdder joined = new LongAdder();

    public long joinedCount() { return joined.sum(); }

    public OrderDto executeKeyed(long customerId, String key, CreateOrderRequest request, Supplier<OrderDto> action) {
        return coalesce(customerId, key, request, () -> execute(action));
    }

    // The bounded batch queue and workers limit DB work on the batching path.
    public OrderDto coalesce(long customerId, String key, CreateOrderRequest request, Supplier<OrderDto> action) {
        var flight = new Flight(customerId, key, request);
        var promise = new CompletableFuture<OrderDto>();
        var existing = pending.putIfAbsent(flight, promise);
        if (existing != null) {
            joined.increment();
            try {
                return existing.get();
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new CheckoutBusyException();
            } catch (ExecutionException failed) {
                if (failed.getCause() instanceof RuntimeException cause) throw cause;
                if (failed.getCause() instanceof Error cause) throw cause;
                throw new IllegalStateException(failed.getCause());
            }
        }
        try {
            // The transactional service returns only after commit.
            var result = action.get();
            promise.complete(result);
            return result;
        } catch (RuntimeException | Error failed) {
            promise.completeExceptionally(failed);
            throw failed;
        } finally {
            pending.remove(flight, promise);
        }
    }

    public <T> T execute(Supplier<T> action) {
        try {
            if (!permits.tryAcquire(0, TimeUnit.NANOSECONDS)) acquireQueued();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new CheckoutBusyException();
        }
        try { return action.get(); }
        finally { permits.release(); }
    }

    private void acquireQueued() throws InterruptedException {
        if (waiting.incrementAndGet() > queueLimit) {
            waiting.decrementAndGet();
            throw new CheckoutBusyException();
        }
        try {
            if (!permits.tryAcquire(waitNanos, TimeUnit.NANOSECONDS)) throw new CheckoutBusyException();
        } finally { waiting.decrementAndGet(); }
    }

    int waiting() { return waiting.get(); }
}
