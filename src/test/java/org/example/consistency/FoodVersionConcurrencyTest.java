package org.example.consistency;

import org.example.common.BusinessException;
import org.example.dto.FoodRequest;
import org.example.entity.OrderStatus;
import org.example.entity.OrderType;
import org.example.entity.PaymentMethod;
import org.example.service.FoodService;
import org.example.service.OrderService;
import org.example.repository.FoodRepository;
import org.example.dto.CreateOrderRequest;
import org.example.shared.api.Role;
import org.springframework.jdbc.core.JdbcTemplate;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.dao.OptimisticLockingFailureException;

import java.math.BigDecimal;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * E3: admin sửa món đồng thời với checkout không được ghi đè tồn kho.
 *
 * <p>Hai luồng gọi {@code updateFood} cùng một món: một luồng thành công, luồng kia phải
 * nhận xung đột phiên bản (@Version). Trên code phase 1 không có version nên cả hai
 * đều thành công và lần ghi sau mất mất tác thay đổi của lần trước (lost update).
 */
class FoodVersionConcurrencyTest extends AbstractIntegrationTest {
    @Autowired FoodService foods;
    @Autowired OrderService orders;
    @Autowired FoodRepository foodRepository;
    @Autowired PlatformTransactionManager transactions;
    @Autowired JdbcTemplate db;

    @Test void concurrentAdminEditDetectsConflict() throws Exception {
        db.update("UPDATE foods SET stock_quantity = 20 WHERE id = 1");
        FoodRequest request = new FoodRequest(1L, "Phở bò đặc biệt", null, new BigDecimal("70000"),
                null, 25, "ACTIVE");

        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch latch = new CountDownLatch(2);
        AtomicInteger successes = new AtomicInteger();
        AtomicInteger conflicts = new AtomicInteger();
        AtomicInteger otherErrors = new AtomicInteger();
        for (int i = 0; i < 2; i++) {
            pool.submit(() -> {
                try {
                    foods.updateFood(1L, request);
                    successes.incrementAndGet();
                } catch (Exception error) {
                    if (error instanceof ObjectOptimisticLockingFailureException
                            || error instanceof BusinessException be && "CONCURRENT_UPDATE".equals(be.code()))
                        conflicts.incrementAndGet();
                    else otherErrors.incrementAndGet();
                } finally {
                    latch.countDown();
                }
            });
        }
        assertTrue(latch.await(30, TimeUnit.SECONDS));
        pool.shutdown();
        assertTrue(pool.awaitTermination(10, TimeUnit.SECONDS));

        assertEquals(1, successes.get(), "ĐÚNG MỘT bản cập nhật được áp dụng");
        assertEquals(1, conflicts.get(), "Bản cập nhật kia bị từ chối do xung đột phiên bản");
        assertEquals(0, otherErrors.get(), "Không được có lỗi khác");
        assertEquals(25, stock(1), "Tồn kho phản ánh đúng một lần cập nhật, không bị ghi đè");
        assertEquals("ACTIVE", foods.getFoodById(1L).status());
    }

    @Test void adminStaleStockCannotOverwriteCheckout() {
        db.update("UPDATE foods SET stock_quantity = 20 WHERE id = 1");
        var request = new FoodRequest(1L, "Phở bò tái", null, new BigDecimal("70000"),
                null, 25, "ACTIVE");
        assertThrows(OptimisticLockingFailureException.class, () ->
                new TransactionTemplate(transactions).executeWithoutResult(tx -> {
                    assertEquals(20, foodRepository.findById(1L).orElseThrow().getStockQuantity());
                    try {
                        CompletableFuture.runAsync(() -> orders.create(4L,
                                new CreateOrderRequest(OrderType.DINE_IN, "B05", null, null, null,
                                        PaymentMethod.CASH, null))).get(10, TimeUnit.SECONDS);
                    } catch (Exception error) {
                        throw new AssertionError("Checkout failed", error);
                    }
                    foods.updateFood(1L, request);
                }));
        assertEquals(18, stock(1), "Checkout reserves two portions, stale admin write rolls back");
    }
}
