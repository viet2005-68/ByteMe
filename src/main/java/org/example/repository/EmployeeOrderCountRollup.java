package org.example.repository;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.util.Map;

@Repository
@RequiredArgsConstructor
public class EmployeeOrderCountRollup {
    private final NamedParameterJdbcTemplate jdbc;

    @Transactional
    public void compact() {
        var ids = jdbc.getJdbcTemplate().queryForList("""
                SELECT id FROM employee_order_count_changes
                ORDER BY id LIMIT 1000 FOR UPDATE SKIP LOCKED
                """, Long.class);
        if (ids.isEmpty()) return;

        var batch = Map.of("ids", ids);
        jdbc.update("""
                INSERT INTO employee_order_counts (status, order_type, total)
                SELECT changes.status, changes.order_type, changes.net_delta
                FROM (
                    SELECT status, order_type, SUM(delta) AS net_delta
                    FROM employee_order_count_changes
                    WHERE id IN (:ids)
                    GROUP BY status, order_type
                ) changes
                ORDER BY changes.status, changes.order_type
                ON DUPLICATE KEY UPDATE total = employee_order_counts.total + changes.net_delta
                """, batch);
        // Earlier IDs may still be uncommitted. Delete only the rows this worker locked.
        jdbc.update("DELETE FROM employee_order_count_changes WHERE id IN (:ids)", batch);
    }
}
