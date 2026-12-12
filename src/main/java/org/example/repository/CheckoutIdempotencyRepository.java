package org.example.repository;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.example.dto.CreateOrderRequest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
@RequiredArgsConstructor
public class CheckoutIdempotencyRepository {
    public record Claim(CreateOrderRequest request, Long orderId) {}
    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;

    public Claim claim(long customerId, String key, CreateOrderRequest request) {
        jdbc.update("""
                INSERT INTO checkout_idempotency (user_id, idempotency_key, request_json)
                VALUES (?, ?, ?)
                ON DUPLICATE KEY UPDATE idempotency_key = checkout_idempotency.idempotency_key
                """, customerId, key, encode(request));
        return jdbc.queryForObject("""
                SELECT request_json, order_id FROM checkout_idempotency
                WHERE user_id = ? AND idempotency_key = ? FOR UPDATE
                """, (rs, row) -> new Claim(decode(rs.getString("request_json")),
                rs.getObject("order_id", Long.class)), customerId, key);
    }

    public void complete(long customerId, String key, long orderId) {
        jdbc.update("UPDATE checkout_idempotency SET order_id = ? WHERE user_id = ? AND idempotency_key = ?",
                orderId, customerId, key);
    }

    private String encode(CreateOrderRequest request) {
        try { return mapper.writeValueAsString(request); }
        catch (JsonProcessingException e) { throw new IllegalStateException("Cannot serialize checkout request", e); }
    }

    private CreateOrderRequest decode(String value) {
        try { return mapper.readValue(value, CreateOrderRequest.class); }
        catch (JsonProcessingException e) { throw new IllegalStateException("Cannot read checkout request", e); }
    }
}
