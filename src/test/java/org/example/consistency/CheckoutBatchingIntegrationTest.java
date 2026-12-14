package org.example.consistency;

import org.example.common.BusinessException;
import org.example.dto.AddToCartRequest;
import org.example.dto.CreateOrderRequest;
import org.example.dto.OrderDto;
import org.example.entity.OrderType;
import org.example.entity.PaymentMethod;
import org.example.service.CartService;
import org.example.service.CheckoutCoordinator;
import org.example.service.OrderService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.Map;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * ADR-07: đặt đơn theo lô trên MySQL thật, đi qua đúng đường của API (CheckoutCoordinator).
 * Gộp lô không được làm thay đổi kết quả: không bán vượt kho, mỗi đơn chứa đúng giỏ của khách đó,
 * tồn kho giảm đúng bằng tổng đã bán.
 */
class CheckoutBatchingIntegrationTest extends AbstractIntegrationTest {
    private static final CreateOrderRequest REQUEST = new CreateOrderRequest(OrderType.DINE_IN, "B05", null, null,
            null, PaymentMethod.CASH, null);

    @Autowired CheckoutCoordinator checkout;
    @Autowired CartService carts;
    @Autowired JdbcTemplate db;
    @Autowired OrderService orders;

    @Test void batchWithManyItemsPersistsEachCartAndConservesStock() {
        db.update("UPDATE foods SET stock_quantity = 100000 WHERE id IN (1,2,3,4)");
        for (long user : List.of(3101L, 3102L)) {
            ensureBuyer(user);
            for (long food : List.of(1L, 2L, 3L, 4L)) carts.addToCart(user, new AddToCartRequest(food, 1));
        }
        var result = orders.createBatch(List.of(new OrderService.CheckoutCommand(3101L, REQUEST),
                new OrderService.CheckoutCommand(3102L, REQUEST)));
        assertEquals(2, result.size());
        for (var order : result) {
            assertEquals(4, order.items().size());
            for (long food : List.of(1L, 2L, 3L, 4L)) assertEquals(1, inOrder(order.id(), food));
        }
        for (long food : List.of(1L, 2L, 3L, 4L)) assertEquals(99998, stock(food));
    }

    private interface Buyer { void run(long userId) throws Exception; }

    private void concurrently(int buyers, long baseUserId, Buyer buyer) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(buyers);
        CountDownLatch start = new CountDownLatch(1), done = new CountDownLatch(buyers);
        for (int i = 0; i < buyers; i++) {
            long userId = baseUserId + i;
            pool.submit(() -> {
                try { start.await(); buyer.run(userId); } catch (Exception ignored) { } finally { done.countDown(); }
            });
        }
        start.countDown();
        assertTrue(done.await(90, TimeUnit.SECONDS), "Không hết lượt trong thời gian chờ");
        pool.shutdown();
    }

    @Test void hotItemSellsExactlyStockThroughBatches() throws Exception {
        final long food = 4L;
        final int buyers = 60, slots = 50;
        db.update("UPDATE foods SET stock_quantity = ? WHERE id = ?", slots, food);
        db.update("DELETE FROM order_items");
        db.update("DELETE FROM orders");
        for (int i = 0; i < buyers; i++) {
            ensureBuyer(1000 + i);
            carts.addToCart(1000 + i, new AddToCartRequest(food, 1));
        }
        long batchesBefore = checkout.batchCount() + checkout.fallbackCount();
        AtomicInteger ok = new AtomicInteger(), insufficient = new AtomicInteger(), other = new AtomicInteger();
        concurrently(buyers, 1000, userId -> {
            try {
                checkout.submit(userId, REQUEST);
                ok.incrementAndGet();
            } catch (BusinessException e) {
                if ("INSUFFICIENT_STOCK".equals(e.code())) insufficient.incrementAndGet(); else other.incrementAndGet();
            } catch (RuntimeException e) {
                other.incrementAndGet();
            }
        });
        assertEquals(slots, ok.get());
        assertEquals(buyers - slots, insufficient.get());
        assertEquals(0, other.get());
        assertEquals(0, stock(food));
        assertEquals(slots, sold(food));
        assertTrue(checkout.batchCount() + checkout.fallbackCount() > batchesBefore, "phải có ít nhất một lô được gộp");
    }

    @Test void everyOrderContainsExactlyItsOwnCartAndStockIsConserved() throws Exception {
        final int buyers = 80;
        db.update("UPDATE foods SET stock_quantity = 100000 WHERE status = 'ACTIVE'");
        int stock1 = stock(1), stock2 = stock(2), stock3 = stock(3);
        Map<Long, Map<Long, Integer>> expected = new ConcurrentHashMap<>();
        for (int i = 0; i < buyers; i++) {
            long userId = 2000 + i;
            ensureBuyer(userId);
            long other = 2 + (i % 2);           // món 2 hoặc 3
            int qty = 1 + (i % 3);
            carts.addToCart(userId, new AddToCartRequest(1L, 1));
            carts.addToCart(userId, new AddToCartRequest(other, qty));
            expected.put(userId, Map.of(1L, inCart(userId, 1), other, inCart(userId, other)));
        }
        long batchedBefore = checkout.batchedOrderCount();
        Map<Long, OrderDto> placed = new ConcurrentHashMap<>();
        concurrently(buyers, 2000, userId -> placed.put(userId, checkout.submit(userId, REQUEST)));

        assertEquals(buyers, placed.size(), "mọi khách đều đặt được đơn");
        for (var entry : placed.entrySet()) {
            long userId = entry.getKey();
            OrderDto order = entry.getValue();
            assertEquals(userId, order.userId());
            Map<Long, Integer> items = new java.util.HashMap<>();
            order.items().forEach(item -> items.merge(item.foodId(), item.quantity(), Integer::sum));
            assertEquals(expected.get(userId), items, "đơn của khách " + userId + " phải đúng giỏ của khách đó");
            for (var food : items.keySet()) assertEquals(items.get(food), inOrder(order.id(), food));
            assertEquals(0, inCart(userId, 1), "giỏ đã được dọn");
        }
        int sold1 = expected.values().stream().mapToInt(m -> m.getOrDefault(1L, 0)).sum();
        int sold2 = expected.values().stream().mapToInt(m -> m.getOrDefault(2L, 0)).sum();
        int sold3 = expected.values().stream().mapToInt(m -> m.getOrDefault(3L, 0)).sum();
        assertEquals(stock1 - sold1, stock(1));
        assertEquals(stock2 - sold2, stock(2));
        assertEquals(stock3 - sold3, stock(3));
        assertTrue(checkout.batchedOrderCount() > batchedBefore, "phải có đơn được đặt theo lô");
    }
}
