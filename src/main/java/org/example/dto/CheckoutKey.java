package org.example.dto;

import java.util.UUID;

public record CheckoutKey(long customerId, UUID requestId) {
    public String message() {
        return customerId + ":" + requestId;
    }

    public static CheckoutKey parse(String payload) {
        String[] parts = payload.split(":", 2);
        return new CheckoutKey(Long.parseLong(parts[0]), UUID.fromString(parts[1]));
    }
}
