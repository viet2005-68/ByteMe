package org.example.consistency;

import org.example.common.BusinessException;
import org.example.dto.CreateOrderRequest;
import org.example.dto.AddToCartRequest;
import org.example.entity.OrderType;
import org.example.entity.PaymentMethod;
import org.example.service.CartService;
import org.example.service.IdempotentCheckoutService;
import org.example.service.OrderService;
import org.example.entity.OrderStatus;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import java.util.concurrent.*;
import java.util.Objects;
import static org.junit.jupiter.api.Assertions.*;

class CheckoutIdempotencyTest extends AbstractIntegrationTest {
    @Autowired IdempotentCheckoutService checkout;
    @Autowired CartService carts;
    @Autowired OrderService orders;
    @Autowired MeterRegistry meters;
    private final CreateOrderRequest request = new CreateOrderRequest(OrderType.DINE_IN, "B05", null, null, null, PaymentMethod.CASH, null);

    @Test void retryReturnsSameOrderAndDifferentPayloadConflicts() {
        int stockBefore = stock(1);
        var first = checkout.create(4, "retry-key", request);
        carts.addToCart(4, new AddToCartRequest(1L, 1));
        var replay = checkout.create(4, "retry-key", request);
        assertEquals(first.id(), replay.id());
        assertEquals(stockBefore - 2, stock(1));
        assertEquals(1, inCart(4, 1));
        var different = new CreateOrderRequest(OrderType.DINE_IN, "B06", null, null, null, PaymentMethod.CASH, null);
        assertEquals("IDEMPOTENCY_KEY_REUSED", assertThrows(BusinessException.class,
                () -> checkout.create(4, "retry-key", different)).code());
        assertEquals("INVALID_IDEMPOTENCY_KEY", assertThrows(BusinessException.class,
                () -> checkout.create(4, "bad key", request)).code());
    }

    @Test void concurrentSameKeyCreatesOnlyOneOrder() throws Exception {
        int before = stock(1);
        var pool = Executors.newFixedThreadPool(2);
        var start = new CountDownLatch(1);
        try {
            Callable<Long> task = () -> { start.await(); return checkout.create(4, "simultaneous", request).id(); };
            var one = pool.submit(task); var two = pool.submit(task); start.countDown();
            assertEquals(one.get(20, TimeUnit.SECONDS), two.get(20, TimeUnit.SECONDS));
            assertEquals(before - 2, stock(1));
            assertEquals(1, db.queryForObject("SELECT COUNT(*) FROM checkout_idempotency WHERE user_id=4 AND idempotency_key='simultaneous'", Integer.class));
        } finally { pool.shutdownNow(); }
    }

    @Test void failedAttemptDoesNotConsumeKey() {
        db.update("UPDATE foods SET stock_quantity=0 WHERE id=1");
        assertEquals("INSUFFICIENT_STOCK", assertThrows(BusinessException.class,
                () -> checkout.create(4, "retry-after-stock", request)).code());
        assertEquals(0, db.queryForObject("SELECT COUNT(*) FROM checkout_idempotency WHERE user_id=4", Integer.class));
        db.update("UPDATE foods SET stock_quantity=20 WHERE id=1");
        assertNotNull(checkout.create(4, "retry-after-stock", request).id());
        assertEquals(18, stock(1));
    }

    @Test void sameKeyIsIndependentForDifferentCustomers() {
        carts.addToCart(5, new AddToCartRequest(1L, 1));
        long first = checkout.create(4, "shared", request).id();
        long second = checkout.create(5, "shared", request).id();
        assertNotEquals(first, second);
    }

    @Test void replayAfterCancellationReturnsCurrentOrderWithoutAnotherCheckout() {
        int before = stock(1);
        long id = checkout.create(4, "cancel-replay", request).id();
        orders.cancel(4, id);
        assertEquals(OrderStatus.CANCELLED, checkout.create(4, "cancel-replay", request).status());
        assertEquals(before, stock(1));
    }

    @Test void migrationCanBeAppliedToExistingDatabaseAndRepeated() {
        db.execute("DROP TABLE checkout_idempotency");
        var migration = new ResourceDatabasePopulator(new ClassPathResource("db/migration/V8__checkout_idempotency.sql"));
        var dataSource = Objects.requireNonNull(db.getDataSource());
        migration.execute(dataSource);
        migration.execute(dataSource);
        assertNotNull(checkout.create(4, "after-migration", request).id());
    }

    @Test void checkoutRecordsLockHoldOnlyAfterTransactionCompletes() {
        var before = meters.find("byteme.checkout.first.lock.held").timer();
        long previous = before == null ? 0 : before.count();
        checkout.create(4, "measured", request);
        var held = meters.find("byteme.checkout.first.lock.held").timer();
        assertNotNull(held);
        assertEquals(previous + 1, held.count());
        assertNotNull(meters.find("byteme.checkout.stock.statement").timer());
    }
}
