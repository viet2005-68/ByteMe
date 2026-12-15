package org.example.repository;

import org.example.dto.OrderHistoryEntry;
import org.example.dto.OrderHistorySlice;
import org.example.dto.OrderReadHeader;
import org.example.dto.OrderReadItem;
import org.example.entity.Order;
import org.example.entity.OrderStatus;
import org.example.entity.OrderType;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Slice;
import org.springframework.data.repository.Repository;
import org.springframework.data.jpa.repository.Query;

import java.util.Collection;
import java.util.List;

public interface OrderReadRepository extends Repository<Order, Long> {

    // Slice fetches one extra header. Sum the original item prices without loading item entities.
    @Query("""
            select new org.example.dto.OrderHistoryEntry(o.id, o.orderType, o.status, o.createdAt, o.updatedAt,
                (select sum(i.unitPrice * i.quantity) from OrderItem i where i.order = o))
            from Order o
            where o.userId = :userId
              and (:status is null or o.status = :status)
              and (:type is null or o.orderType = :type)
            order by o.createdAt desc, o.id desc
            """)
    Slice<OrderHistoryEntry> searchCustomerHistory(long userId, OrderStatus status, OrderType type, Pageable pageable);

    default OrderHistorySlice customerHistory(long userId, OrderStatus status, OrderType type, int page, int size) {
        var slice = searchCustomerHistory(userId, status, type, PageRequest.of(page, size));
        return new OrderHistorySlice(slice.getContent(), page, size, slice.hasNext());
    }

    @Query("""
            select new org.example.dto.OrderReadHeader(o.id, o.userId, o.orderType, o.status,
                o.tableNumber, o.recipientName, o.shippingPhone, o.shippingAddress, o.paymentMethod,
                o.note, o.confirmedBy, o.confirmedAt, o.cancelledAt, o.completedAt, o.createdAt, o.updatedAt)
            """ + OrderRepository.FILTER + " order by o.createdAt desc, o.id desc")
    List<OrderReadHeader> searchHeaders(Long userId, Collection<OrderStatus> statuses, OrderType type,
            Pageable pageable);

    default List<OrderReadHeader> findHeaders(Long userId, Collection<OrderStatus> statuses, OrderType type,
            int page, int size) {
        return searchHeaders(userId, statuses, type, PageRequest.of(page, size));
    }

    @Query("""
            select new org.example.dto.OrderReadItem(i.order.id, i.foodId, i.foodName, i.unitPrice, i.quantity)
            from OrderItem i
            where i.order.id in :orderIds
            order by i.order.id, i.id
            """)
    List<OrderReadItem> findItems(List<Long> orderIds);
}
