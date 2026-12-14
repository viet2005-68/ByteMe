package org.example.controller;

import org.example.entity.OrderStatus;
import org.example.entity.OrderType;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.function.Supplier;

final class EmployeeOrderPages {
    private record Query(OrderStatus status, OrderType type, int page, int size) {}

    private final ConcurrentMap<Query, CompletableFuture<byte[]>> inFlight = new ConcurrentHashMap<>();

    byte[] get(OrderStatus status, OrderType type, int page, int size, Supplier<byte[]> read) {
        var query = new Query(status, type, page, size);
        var result = new CompletableFuture<byte[]>();
        var existing = inFlight.putIfAbsent(query, result);
        if (existing != null) return await(existing);

        try {
            byte[] orders = read.get();
            inFlight.remove(query, result);
            result.complete(orders);
            return orders;
        } catch (RuntimeException | Error failure) {
            inFlight.remove(query, result);
            result.completeExceptionally(failure);
            throw failure;
        }
    }

    private static byte[] await(CompletableFuture<byte[]> existing) {
        try {
            return existing.join();
        } catch (CompletionException failure) {
            if (failure.getCause() instanceof RuntimeException cause) throw cause;
            if (failure.getCause() instanceof Error cause) throw cause;
            throw failure;
        }
    }
}
