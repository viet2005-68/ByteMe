package org.example.repository;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.example.dto.CreateOrderRequest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.jdbc.core.RowCallbackHandler;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.SortedMap;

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

    public record KeyRequest(String key, CreateOrderRequest input) {}

    // Acquire keys in customer order. Never overwrite the payload of an earlier claim.
    public Map<Long, Claim> claimBatch(SortedMap<Long,KeyRequest> requests) {
        if (requests.isEmpty()) return Map.of();
        var args = new ArrayList<Object>();
        var pairs = new ArrayList<Object>();
        requests.forEach((user, req) -> {
            Collections.addAll(args, user, req.key(), encode(req.input()));
            Collections.addAll(pairs, user, req.key());
        });
        jdbc.update("INSERT INTO checkout_idempotency(user_id,idempotency_key,request_json) VALUES "
                + String.join(",", Collections.nCopies(requests.size(), "(?,?,?)"))
                + " ON DUPLICATE KEY UPDATE idempotency_key=checkout_idempotency.idempotency_key", args.toArray());
        var result = new HashMap<Long,Claim>();
        // The upsert above already holds X locks on our keys until commit.
        // Read only these PKs. A locking scan on the tuple IN list could wait
        // on unrelated keys held by a concurrent batch.
        jdbc.query("SELECT c.user_id,c.request_json,c.order_id FROM "
                        + keysTable(requests.size(), false) + matchClaims(),
                (RowCallbackHandler) rs -> result.put(rs.getLong(1),
                        new Claim(decode(rs.getString(2)), rs.getObject(3,Long.class))), pairs.toArray());
        if (!result.keySet().equals(requests.keySet())) throw new IllegalStateException("Missing idempotency claims");
        return result;
    }

    public void completeBatch(SortedMap<Long,Long> created, Map<Long,String> keys) {
        if (created.isEmpty()) return;
        var args = new ArrayList<Object>();
        created.forEach((user, id) -> Collections.addAll(args, user, keys.get(user), id));
        int updated = jdbc.update("UPDATE " + keysTable(created.size(), true) + matchClaims()
                + " SET c.order_id=k.oid WHERE c.order_id IS NULL", args.toArray());
        if (updated != created.size()) throw new IllegalStateException("Incomplete idempotency mappings");
    }

    // Use the same types and case-sensitive collation as the composite PK.
    // Drive both reads and updates from the small list of keys in this batch.
    private static String keysTable(int size, boolean withOrderId) {
        String row = "SELECT CAST(? AS UNSIGNED) AS uid, CAST(? AS CHAR CHARACTER SET ascii) COLLATE ascii_bin AS ik"
                + (withOrderId ? ", CAST(? AS UNSIGNED) AS oid" : "");
        return "(" + String.join(" UNION ALL ", Collections.nCopies(size, row)) + ") AS k";
    }

    private static String matchClaims() {
        return " STRAIGHT_JOIN checkout_idempotency AS c FORCE INDEX (PRIMARY)"
                + " ON c.user_id=k.uid AND c.idempotency_key=k.ik";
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
