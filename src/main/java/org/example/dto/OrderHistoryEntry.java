package org.example.dto;

import org.example.entity.OrderStatus;
import org.example.entity.OrderType;

import java.math.BigDecimal;
import java.time.Instant;

public record OrderHistoryEntry(Long id, OrderType orderType, OrderStatus status,
                                Instant createdAt, Instant updatedAt, BigDecimal totalAmount) {
    public OrderHistoryEntry {
        if (totalAmount == null) totalAmount = new BigDecimal("0.00");
    }
}
