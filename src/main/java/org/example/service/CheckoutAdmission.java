package org.example.service;

import org.example.common.CheckoutBusyException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import java.time.Duration;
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
