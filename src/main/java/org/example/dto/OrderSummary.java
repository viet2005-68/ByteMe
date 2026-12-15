package org.example.dto;

import org.example.entity.OrderStatus;
import org.example.entity.OrderType;

import java.time.Instant;

public record OrderSummary(Long id, OrderType orderType, OrderStatus status, String tableNumber,
        Instant createdAt, Instant updatedAt) {}
