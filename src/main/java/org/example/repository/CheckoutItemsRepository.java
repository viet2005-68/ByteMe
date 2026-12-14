package org.example.repository;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

@Repository
@RequiredArgsConstructor
public class CheckoutItemsRepository {
    private final JdbcTemplate jdbc;

    public record Stock(long id, String name, BigDecimal price, int available, String status) {}

    public Map<Long, Stock> lockStock(List<Long> ids) {
        String placeholders = String.join(",", Collections.nCopies(ids.size(), "?"));
        return jdbc.query("""
                SELECT id, name, price, stock_quantity, status FROM foods FORCE INDEX (PRIMARY)
                WHERE id IN (%s) ORDER BY id FOR UPDATE
                """.formatted(placeholders), (rs, i) -> new Stock(rs.getLong(1), rs.getString(2),
                rs.getBigDecimal(3), rs.getInt(4), rs.getString(5)), ids.toArray()).stream()
                .collect(Collectors.toMap(Stock::id, Function.identity()));
    }

    // All foods for this order are already locked. The unique (order_id, food_id)
    // constraint ensures exactly one deduction per food, including quantities above one.
    public void insertAndDeduct(long orderId, Map<Long, Integer> quantities, Map<Long, Stock> locked) {
        String rows = String.join(",", Collections.nCopies(quantities.size(), "(?, ?, ?, ?, ?)"));
        jdbc.update("""
                INSERT INTO order_items (order_id, food_id, food_name, unit_price, quantity) VALUES
                """ + rows, statement -> {
            int i = 1;
            for (var line : quantities.entrySet()) {
                Stock stock = locked.get(line.getKey());
                statement.setLong(i++, orderId);
                statement.setLong(i++, stock.id());
                statement.setString(i++, stock.name());
                statement.setBigDecimal(i++, stock.price());
                statement.setInt(i++, line.getValue());
            }
        });
        int changed = jdbc.update("""
                UPDATE order_items i STRAIGHT_JOIN foods f ON f.id = i.food_id
                SET f.stock_quantity = f.stock_quantity - i.quantity, f.version = f.version + 1
                WHERE i.order_id = ? AND f.status = 'ACTIVE' AND i.quantity > 0 AND f.stock_quantity >= i.quantity
                """, orderId);
        if (changed != quantities.size()) throw new IllegalStateException("Checkout stock update incomplete");
    }
}
