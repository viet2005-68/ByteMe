package org.example.repository;

import jakarta.persistence.EntityManager;
import lombok.RequiredArgsConstructor;
import org.example.entity.Order;
import org.example.entity.OrderItem;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.util.ArrayList;
import java.util.List;
import java.util.StringJoiner;

/** Writes new checkout snapshots on the same transaction/connection as the order. */
@Repository
@RequiredArgsConstructor
public class OrderItemWriteRepository {
    private static final int CHUNK_SIZE = 100;
    private final JdbcTemplate jdbc;
    private final EntityManager entities;

    public Order insertAndReload(Order order, List<OrderItem> items) {
        for (int start = 0; start < items.size(); start += CHUNK_SIZE) {
            List<OrderItem> chunk = items.subList(start, Math.min(start + CHUNK_SIZE, items.size()));
            var values = new StringJoiner(",");
            var parameters = new ArrayList<Object>(chunk.size() * 5);
            for (var item : chunk) {
                values.add("(?, ?, ?, ?, ?)");
                parameters.add(order.getId());
                parameters.add(item.getFoodId());
                parameters.add(item.getFoodName());
                parameters.add(item.getUnitPrice());
                parameters.add(item.getQuantity());
            }
            jdbc.update("INSERT INTO order_items (order_id, food_id, food_name, unit_price, quantity) VALUES " + values,
                    parameters.toArray());
        }
        // The new order's initialized collection is empty because JDBC bypassed Hibernate.
        // Reload its managed children explicitly, then reconcile the inverse collection so
        // subsequent reads in this transaction observe the inserted rows as well.
        entities.detach(order);
        Order reloaded = entities.find(Order.class, order.getId());
        var managedItems = entities.createQuery("select i from OrderItem i where i.order.id = :id order by i.id", OrderItem.class)
                .setParameter("id", order.getId()).getResultList();
        reloaded.getItems().clear();
        reloaded.getItems().addAll(managedItems);
        return reloaded;
    }
}
