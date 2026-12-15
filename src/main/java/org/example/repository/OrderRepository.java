package org.example.repository;

import org.example.dto.OrderSummary;
import org.example.dto.StaffQueueSlice;
import org.springframework.data.domain.Slice;
import org.example.entity.OrderStatus;
import org.example.entity.OrderType;
import org.example.entity.Order;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.jpa.repository.Lock;
import jakarta.persistence.LockModeType;
import java.util.Optional;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Set;

public interface OrderRepository extends JpaRepository<Order, Long> {
    @Query("select o from Order o left join fetch o.items where o.id = :id")
    Optional<Order> findWithItemsById(Long id);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select o from Order o where o.id = :id")
    Optional<Order> findByIdForUpdate(Long id);
    // Null owner or type disables that filter.
    String FILTER = """
            from Order o
            where (:userId is null or o.userId = :userId)
              and (:type is null or o.orderType = :type)
              and o.status in :statuses
            """;

    @Query("select o " + FILTER + " order by o.createdAt desc, o.id desc")
    List<Order> search(Long userId, Collection<OrderStatus> statuses, OrderType type, Pageable pageable);

    String EMPLOYEE_SUMMARIES = """
            select new org.example.dto.OrderSummary(o.id, o.orderType, o.status, o.tableNumber,
                o.createdAt, o.updatedAt)
            from Order o
            where o.status in :statuses and (:type is null or o.orderType = :type)
            order by o.createdAt desc, o.id desc
            """;

    @Query(EMPLOYEE_SUMMARIES)
    Slice<OrderSummary> searchQueue(Collection<OrderStatus> statuses, OrderType type, Pageable pageable);

    default StaffQueueSlice queue(Collection<OrderStatus> statuses, OrderType type, int page, int size) {
        var slice = searchQueue(statuses, type, PageRequest.of(page, size));
        return new StaffQueueSlice(slice.getContent(), page, size, slice.hasNext());
    }

    @Query(EMPLOYEE_SUMMARIES)
    List<OrderSummary> searchEmployeeSummaries(Collection<OrderStatus> statuses, OrderType type, Pageable pageable);

    default List<OrderSummary> findEmployeeSummaries(Collection<OrderStatus> statuses, OrderType type, int page, int size) {
        return searchEmployeeSummaries(statuses, type, PageRequest.of(page, size));
    }

    @Query("select count(o) " + FILTER)
    long countMatching(Long userId, Collection<OrderStatus> statuses, OrderType type);

    // Employee queries have no owner filter. Avoid referencing user_id in these counts so MySQL
    // can count directly from the covering status indexes, even with prepared statements.
    long countByStatus(OrderStatus status);

    long countByStatusAndOrderType(OrderStatus status, OrderType type);

    // Visit one index range per active status. Match the collation of orders.status.
    @Query(value = """
            select count(*)
            from json_table(:activeStatuses, '$[*]' columns (
                status varchar(20) character set utf8mb4 collate utf8mb4_0900_as_cs path '$'
            )) active
            straight_join orders o on o.status = active.status
            where (:type is null or o.order_type = :type)
            """, nativeQuery = true)
    long countEmployeeQueue(String activeStatuses, String type);

    default List<Order> findPage(Long userId, Collection<OrderStatus> statuses, OrderType type, int page, int size) {
        return search(userId, statuses, type, PageRequest.of(page, size));
    }

    // Chuyển đơn sang CANCELLED chỉ khi đơn còn trong một trạng thái cho phép hủy.
    // Trả 0 nếu đơn đã thay đổi trạng thái (đã hủy/đã hoàn thành...): caller không hoàn kho,
    // tránh hoàn hai lần khi hai yêu cầu hủy cùng đơn chạy đồng thời.
    @Modifying
    @Query("""
            update Order o
            set o.status = :nextStatus, o.cancelledAt = :cancelledAt, o.updatedAt = :updatedAt
            where o.id = :id and o.status in :statuses""")
    int cancelIf(Long id, OrderStatus nextStatus, Instant cancelledAt, Instant updatedAt, Set<OrderStatus> statuses);
}
