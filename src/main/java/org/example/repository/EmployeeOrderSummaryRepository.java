package org.example.repository;

import lombok.RequiredArgsConstructor;
import org.example.dto.OrderSummary;
import org.example.dto.OrderSummaryPage;
import org.example.entity.OrderStatus;
import org.example.entity.OrderType;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;

@Repository
@RequiredArgsConstructor
public class EmployeeOrderSummaryRepository {
    // The total and page share the same statement snapshot. The outer join also returns totals for empty pages.
    private static final String PAGE_WITH_TOTAL = """
            SELECT p.id, p.order_type, p.status, p.table_number, p.created_at, p.updated_at, totals.total_elements
            FROM (
                %s
            ) totals
            LEFT JOIN (
                SELECT id, order_type, status, table_number, created_at, updated_at
                FROM orders
                WHERE status IN (:statuses) AND (:type IS NULL OR order_type = :type)
                ORDER BY created_at DESC, id DESC
                LIMIT :size OFFSET :offset
            ) p ON TRUE
            ORDER BY p.created_at DESC, p.id DESC
            """.formatted(OrderRepository.EMPLOYEE_ORDER_TOTALS);

    private final NamedParameterJdbcTemplate jdbc;

    public OrderSummaryPage findPage(List<String> statuses, OrderType type, int page, int size) {
        var params = new MapSqlParameterSource()
                .addValue("statuses", statuses)
                .addValue("type", type == null ? null : type.name())
                .addValue("size", size)
                .addValue("offset", (long) page * size);
        return jdbc.query(PAGE_WITH_TOTAL, params, rows -> {
            long total = 0;
            var orders = new ArrayList<OrderSummary>(size);
            while (rows.next()) {
                total = rows.getLong("total_elements");
                Long id = rows.getObject("id", Long.class);
                if (id != null) {
                    orders.add(new OrderSummary(id, OrderType.valueOf(rows.getString("order_type")),
                            OrderStatus.valueOf(rows.getString("status")), rows.getString("table_number"),
                            rows.getObject("created_at", LocalDateTime.class).toInstant(ZoneOffset.UTC),
                            rows.getObject("updated_at", LocalDateTime.class).toInstant(ZoneOffset.UTC)));
                }
            }
            return new OrderSummaryPage(orders, page, size, total);
        });
    }
}
