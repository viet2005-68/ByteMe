package org.example.repository;

import lombok.RequiredArgsConstructor;
import org.example.dto.CheckoutKey;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.util.Collections;
import java.util.List;
import java.util.UUID;

@Repository
@RequiredArgsConstructor
public class CheckoutRequestRepository {
    private final JdbcTemplate jdbc;

    public record Request(String status, Long orderId, String errorCode, String command, String cart) {}

    public int enqueueFromCart(CheckoutKey key, String command) {
        return jdbc.update("""
                INSERT INTO checkout_requests (customer_id, request_id, command_json, cart_json)
                SELECT ?, ?, ?, JSON_ARRAYAGG(JSON_OBJECT('lineId', i.id, 'foodId', i.food_id, 'quantity', i.quantity))
                FROM carts c JOIN cart_items i ON i.cart_id = c.id
                WHERE c.user_id = ?
                HAVING COUNT(*) > 0
                """, key.customerId(), key.requestId().toString(), command, key.customerId());
    }

    public Request find(CheckoutKey key, boolean lock) {
        String sql = """
                SELECT status, order_id, error_code, command_json, cart_json
                FROM checkout_requests WHERE customer_id = ? AND request_id = ?
                """;
        return jdbc.query(sql + (lock ? " FOR UPDATE" : ""), (rs, row) -> new Request(
                        rs.getString(1), rs.getObject(2, Long.class), rs.getString(3),
                        rs.getString(4), rs.getString(5)),
                key.customerId(), key.requestId().toString()).stream().findFirst().orElse(null);
    }

    public void created(CheckoutKey key, long orderId) {
        jdbc.update("""
                UPDATE checkout_requests SET published = TRUE, status = 'CREATED', order_id = ?
                WHERE customer_id = ? AND request_id = ?
                """, orderId, key.customerId(), key.requestId().toString());
    }

    public void fail(CheckoutKey key, String code) {
        jdbc.update("""
                UPDATE checkout_requests SET published = TRUE, status = 'FAILED', error_code = ?
                WHERE customer_id = ? AND request_id = ? AND status = 'QUEUED'
                """, code, key.customerId(), key.requestId().toString());
    }

    public List<CheckoutKey> unpublished() {
        return jdbc.query("""
                SELECT customer_id, request_id FROM checkout_requests
                WHERE published = FALSE AND status = 'QUEUED' ORDER BY created_at LIMIT 128 FOR UPDATE SKIP LOCKED
                """, (rs, row) -> new CheckoutKey(rs.getLong(1), UUID.fromString(rs.getString(2))));
    }

    public void published(List<CheckoutKey> confirmed) {
        if (confirmed.isEmpty()) return;
        // A delivery can already be processing while the publisher waits for the confirm.
        // The consumer marks those rows on commit. On rollback they remain retryable.
        List<CheckoutKey> available = jdbc.query("""
                SELECT customer_id, request_id FROM checkout_requests
                WHERE (customer_id, request_id) IN (%s) AND published = FALSE AND status = 'QUEUED'
                FOR UPDATE SKIP LOCKED
                """.formatted(placeholders(confirmed)), (rs, row) ->
                new CheckoutKey(rs.getLong(1), UUID.fromString(rs.getString(2))), parameters(confirmed));
        if (available.isEmpty()) return;
        jdbc.update("UPDATE checkout_requests SET published = TRUE WHERE (customer_id, request_id) IN ("
                + placeholders(available) + ")", parameters(available));
    }

    private static String placeholders(List<CheckoutKey> keys) {
        return String.join(",", Collections.nCopies(keys.size(), "(?, ?)"));
    }

    private static Object[] parameters(List<CheckoutKey> keys) {
        Object[] values = new Object[2 * keys.size()];
        int i = 0;
        for (CheckoutKey key : keys) {
            values[i++] = key.customerId();
            values[i++] = key.requestId().toString();
        }
        return values;
    }
}
