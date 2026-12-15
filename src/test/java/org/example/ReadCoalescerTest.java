package org.example;

import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.example.common.ReadCoalescer;
import org.junit.jupiter.api.Test;

import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.*;

class ReadCoalescerTest {
    @Test void shareOnlyOverlappingLoadsWithTheSameKey() throws Exception {
        exercise(false);
    }

    @Test void waitersReceiveTheOriginalFailureAndCanRetry() throws Exception {
        exercise(true);
    }

    private void exercise(boolean failLeader) throws Exception {
        var reads = new ReadCoalescer<String, Integer>();
        var started = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var waiter = new AtomicReference<Thread>();
        var error = new IllegalArgumentException("load failed");
        try (var workers = Executors.newFixedThreadPool(2)) {
            var first = workers.submit(() -> reads.read("a", () -> {
                started.countDown();
                try {
                    assertTrue(release.await(6, TimeUnit.SECONDS));
                } catch (InterruptedException e) {
                    throw new AssertionError(e);
                }
                if (failLeader) throw error;
                return 1;
            }));
            try {
                assertTrue(started.await(3, TimeUnit.SECONDS));
                var second = workers.submit(() -> {
                    waiter.set(Thread.currentThread());
                    return reads.read("a", () -> fail("duplicate load"));
                });
                await().atMost(Duration.ofSeconds(3)).until(() ->
                        waiter.get() != null && waiter.get().getState() == Thread.State.TIMED_WAITING);
                assertEquals(2, reads.read("b", () -> 2));
                release.countDown();
                for (var future : java.util.List.of(first, second)) {
                    if (failLeader) assertSame(error, assertThrows(ExecutionException.class, future::get).getCause());
                    else assertEquals(1, future.get());
                }
                assertEquals(3, reads.read("a", () -> 3));
            } finally {
                release.countDown();
            }
        }
    }
}
