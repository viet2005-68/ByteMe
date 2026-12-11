package org.example.repository;

import lombok.RequiredArgsConstructor;
import org.example.common.PageQuery;
import org.example.dto.DailySalesDto;
import org.example.dto.PageResult;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

@Repository
@RequiredArgsConstructor
public class SalesReportRepository {

    public record CompletedOrder(LocalDate date, long unitsSold, BigDecimal value) {}

    private static final String SALES_DAYS = "FROM sales_report_daily WHERE sale_date BETWEEN ? AND ?";
    private static final String LIST_SALES_DAYS = "SELECT sale_date, completed_orders, units_sold, completed_order_value "
            + SALES_DAYS + " ORDER BY sale_date";
    private static final RowMapper<DailySalesDto> DAILY_SALE = (rs, row) -> new DailySalesDto(
            rs.getObject("sale_date", LocalDate.class), rs.getLong("completed_orders"), rs.getLong("units_sold"),
            rs.getBigDecimal("completed_order_value"));

    private final JdbcTemplate jdbc;

    public CompletedOrder findCompletedOrder(long orderId) {
        return jdbc.queryForObject("""
                SELECT DATE(o.completed_at) AS sale_date, SUM(i.quantity) AS units_sold,
                       SUM(i.unit_price * i.quantity) AS order_value
                FROM orders o JOIN order_items i ON i.order_id = o.id
                WHERE o.id = ? AND o.status = 'COMPLETED' AND o.completed_at IS NOT NULL
                GROUP BY o.id, o.completed_at
                """, (rs, row) -> new CompletedOrder(rs.getObject("sale_date", LocalDate.class),
                rs.getLong("units_sold"), rs.getBigDecimal("order_value")), orderId);
    }

    public boolean recordOnce(long orderId, CompletedOrder order) {
        try {
            jdbc.update("""
                    INSERT INTO sales_report_orders (order_id, sale_date, units_sold, completed_order_value)
                    VALUES (?, ?, ?, ?)
                    """, orderId, order.date(), order.unitsSold(), order.value());
            return true;
        } catch (DuplicateKeyException alreadyProjected) {
            return false;
        }
    }

    public void addToDay(CompletedOrder order) {
        jdbc.update("""
                INSERT INTO sales_report_daily (sale_date, completed_orders, units_sold, completed_order_value)
                VALUES (?, 1, ?, ?) AS incoming
                ON DUPLICATE KEY UPDATE completed_orders = sales_report_daily.completed_orders + 1,
                    units_sold = sales_report_daily.units_sold + incoming.units_sold,
                    completed_order_value = sales_report_daily.completed_order_value + incoming.completed_order_value
                """, order.date(), order.unitsSold(), order.value());
    }

    public List<DailySalesDto> findDays(LocalDate from, LocalDate to) {
        return jdbc.query(LIST_SALES_DAYS, DAILY_SALE, from, to);
    }

    public PageResult<DailySalesDto> findDays(LocalDate from, LocalDate to, PageQuery pagination) {
        var content = jdbc.query(LIST_SALES_DAYS + " LIMIT ? OFFSET ?", DAILY_SALE,
                from, to, pagination.size(), pagination.offset());
        long total = jdbc.queryForObject("SELECT COUNT(*) " + SALES_DAYS, Long.class, from, to);
        return new PageResult<>(content, total);
    }
}
