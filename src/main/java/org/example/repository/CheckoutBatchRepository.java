package org.example.repository;

import lombok.RequiredArgsConstructor;
import org.example.entity.Order;
import org.example.entity.OrderItem;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Repository;

import java.sql.Statement;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Repository
@RequiredArgsConstructor
public class CheckoutBatchRepository {
    private final JdbcTemplate jdbc;

    private static String repeat(String tuple, int n) {
        return String.join(",", Collections.nCopies(n, tuple));
    }

    // Cart writes acquire the parent row first. Hold those locks until commit.
    public Map<Long, Map<Long, Integer>> takeCarts(List<Long> users) {
        var owners = new LinkedHashMap<Long, Long>();
        jdbc.query("SELECT id,user_id FROM carts WHERE user_id IN (" + repeat("?",users.size())
                        + ") ORDER BY user_id FOR UPDATE",
                (RowCallbackHandler) r -> owners.put(r.getLong(1),r.getLong(2)), users.toArray());
        Map<Long, Map<Long, Integer>> result = new HashMap<>();
        if (owners.isEmpty()) return result;
        var ids = owners.keySet().toArray();
        String where = " WHERE cart_id IN (" + repeat("?", ids.length) + ")";
        int[] count = {0};
        jdbc.query("SELECT cart_id,food_id,quantity FROM cart_items" + where + " ORDER BY cart_id,id",
                (RowCallbackHandler) r -> {
                    result.computeIfAbsent(owners.get(r.getLong(1)), k -> new LinkedHashMap<>())
                            .put(r.getLong(2), r.getInt(3));
                    count[0]++;
                }, ids);
        if (jdbc.update("DELETE FROM cart_items" + where, ids) != count[0])
            throw new IllegalStateException("Cart changed during checkout");
        return result;
    }

    public void insertOrders(List<Order> batch) {
        String sql = "INSERT INTO orders (user_id,status,order_type,table_number,recipient_name,shipping_phone,"
                + "shipping_address,payment_method,note,created_at,updated_at) VALUES "
                + repeat("(?,?,?,?,?,?,?,?,?,?,?)", batch.size());
        var keys = new GeneratedKeyHolder();
        int inserted = jdbc.update(connection -> {
            var ps = connection.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS);
            int i = 1;
            for (Order o : batch) {
                ps.setLong(i++,o.getUserId());
                ps.setString(i++,o.getStatus().name());
                ps.setString(i++,o.getOrderType().name());
                ps.setString(i++,o.getTableNumber());
                ps.setString(i++,o.getRecipientName());
                ps.setString(i++,o.getShippingPhone());
                ps.setString(i++,o.getShippingAddress());
                ps.setString(i++,o.getPaymentMethod().name());
                ps.setString(i++,o.getNote());
                ps.setTimestamp(i++,Timestamp.from(o.getCreatedAt()));
                ps.setTimestamp(i++,Timestamp.from(o.getUpdatedAt()));
            }
            return ps;
        }, keys);
        if (inserted != batch.size() || keys.getKeyList().size() != inserted)
            throw new IllegalStateException("Missing generated keys");
        // Verify Connector/J's multi-row keys before linking items. Any mismatch
        // rolls back the whole batch and the coordinator falls back to singles.
        var ids = keys.getKeyList().stream().map(k -> ((Number) k.values().iterator().next()).longValue()).toArray();
        Map<Long, Long> owners = new HashMap<>();
        jdbc.query("SELECT id,user_id FROM orders WHERE id IN (" + repeat("?",ids.length) + ")",
                (RowCallbackHandler) r -> owners.put(r.getLong(1),r.getLong(2)), ids);
        for (int i = 0; i < inserted; i++) {
            Order o = batch.get(i);
            if (!o.getUserId().equals(owners.get(ids[i]))) throw new IllegalStateException("Generated key mismatch");
            o.setId((Long) ids[i]);
        }
    }

    public void insertItems(List<OrderItem> items) {
        for (int from = 0; from < items.size(); from += 500) {
            var chunk = items.subList(from, Math.min(from + 500, items.size()));
            var args = new ArrayList<Object>(5 * chunk.size());
            for (var item : chunk) {
                Collections.addAll(args, item.getOrder().getId(), item.getFoodId(),
                        item.getFoodName(), item.getUnitPrice(), item.getQuantity());
            }
            int affected = jdbc.update("INSERT INTO order_items (order_id,food_id,food_name,unit_price,quantity) VALUES "
                    + repeat("(?,?,?,?,?)",chunk.size()), args.toArray());
            if (affected != chunk.size()) throw new IllegalStateException("Incomplete order items");
        }
    }
}
