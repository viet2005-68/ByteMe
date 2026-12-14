package org.example.service;

import org.junit.jupiter.api.Test;
import org.example.common.CheckoutBusyException;
import java.time.Duration;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;

class CheckoutAdmissionTest {
    @Test void queueIsBoundedAndWaitingHappensBeforeAction() throws Exception {
        var admission = new CheckoutAdmission(1, 1, Duration.ofSeconds(3));
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var pool = Executors.newFixedThreadPool(2);
        try {
            var first = pool.submit(() -> admission.execute(() -> {
                entered.countDown();
                try { if (!release.await(5, TimeUnit.SECONDS)) throw new AssertionError("timeout"); }
                catch (InterruptedException e) { throw new AssertionError(e); }
                return 1;
            }));
            assertTrue(entered.await(3, TimeUnit.SECONDS));
            var second = pool.submit(() -> admission.execute(() -> 2));
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
            while (admission.waiting() != 1 && System.nanoTime() < deadline) Thread.onSpinWait();
            assertEquals(1, admission.waiting());
            assertThrows(CheckoutBusyException.class, () -> admission.execute(() -> 3));
            assertFalse(second.isDone());
            release.countDown();
            assertEquals(1, first.get(3, TimeUnit.SECONDS));
            assertEquals(2, second.get(3, TimeUnit.SECONDS));
        } finally { release.countDown(); pool.shutdownNow(); }
    }

    @Test void permitIsReleasedWhenActionThrows() {
        var admission = new CheckoutAdmission(1, 0, Duration.ZERO);
        assertThrows(IllegalArgumentException.class, () -> admission.execute(() -> { throw new IllegalArgumentException(); }));
        assertEquals(7, admission.execute(() -> 7));
    }

    @Test void waitingRequestTimesOutWithoutExecutingItsAction() throws Exception {
        var admission = new CheckoutAdmission(1, 1, Duration.ofMillis(50));
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var pool = Executors.newSingleThreadExecutor();
        try {
            var first = pool.submit(() -> admission.execute(() -> {
                entered.countDown();
                try { if (!release.await(5, TimeUnit.SECONDS)) throw new AssertionError("timeout"); }
                catch (InterruptedException e) { throw new AssertionError(e); }
                return 1;
            }));
            assertTrue(entered.await(3, TimeUnit.SECONDS));
            assertThrows(CheckoutBusyException.class, () -> admission.execute(() -> { throw new AssertionError("must not run"); }));
            release.countDown();
            assertEquals(1, first.get(3, TimeUnit.SECONDS));
            assertEquals(2, admission.execute(() -> 2));
        } finally { release.countDown(); pool.shutdownNow(); }
    }
}
