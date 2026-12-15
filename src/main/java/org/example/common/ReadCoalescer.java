package org.example.common;

import org.springframework.dao.QueryTimeoutException;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;

/** Share a single in-flight load per key on this instance, before starting a DB transaction.
 * The caller must include the entire visibility scope and all filters in the key. */
public final class ReadCoalescer<K, V> {
    private final ConcurrentHashMap<K, FutureTask<V>> active = new ConcurrentHashMap<>();

    public V read(K key, Supplier<V> load) {
        var candidate = new FutureTask<>(load::get);
        var task = active.putIfAbsent(key, candidate);
        if (task == null) {
            task = candidate;
            try {
                task.run();
            } finally {
                active.remove(key, task);
            }
        }
        try {
            return task.get(4, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new QueryTimeoutException("Read interrupted", e);
        } catch (TimeoutException e) {
            // A waiter must not cancel the shared query or remove the leader's entry.
            throw new QueryTimeoutException("Timed out waiting for a shared read", e);
        } catch (ExecutionException e) {
            if (e.getCause() instanceof RuntimeException cause) throw cause;
            if (e.getCause() instanceof Error cause) throw cause;
            throw new IllegalStateException(e.getCause());
        }
    }
}
