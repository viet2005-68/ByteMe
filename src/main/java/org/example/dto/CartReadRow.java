package org.example.dto;

/** A cart with no items has a row with a null itemId. */
public record CartReadRow(Long cartId, Long itemId, Integer quantity, FoodDto food) {}
