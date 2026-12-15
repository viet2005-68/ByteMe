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
import java.util.List;
import java.util.Map;
import org.example.service.OrderService.CheckoutCommand;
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

    @Test void batchRetryKeepsTheNextCartAndPreservesInputOrderAcrossMixedRequests() {
        var first = checkout.create(4, "replay", request);
        carts.addToCart(4L, new AddToCartRequest(1L, 3));
        carts.addToCart(6L, new AddToCartRequest(1L, 2));
        var commands = List.of(new CheckoutCommand(6, request), new CheckoutCommand(4, request),
                new CheckoutCommand(5, request));
        var result = checkout.createBatch(commands, Map.of(4L,"replay",6L,"replay"));
        assertEquals(List.of(6L,4L,5L),result.stream().map(r -> r.userId()).toList());
        assertEquals(first.id(),result.get(1).id());
        assertEquals(result.get(0).id(),checkout.create(6,"replay",request).id());
        assertEquals(3, inCart(4,1));
        assertEquals(2, db.queryForObject("SELECT COUNT(*) FROM checkout_idempotency",Integer.class));
    }

    @Test void conflictRollsBackOtherClaimsAndRetryStillWorks() {
        var first = checkout.create(4,"prior",request);
        var different = new CreateOrderRequest(OrderType.DINE_IN,"Z12",null,null,null,PaymentMethod.CASH,null);
        var commands = List.of(new CheckoutCommand(5,request),new CheckoutCommand(4,different));
        var error = assertThrows(BusinessException.class, () -> checkout.createBatch(commands,Map.of(4L,"prior",5L,"new")));
        assertEquals("IDEMPOTENCY_KEY_REUSED",error.code());
        assertEquals(0,db.queryForObject("SELECT COUNT(*) FROM checkout_idempotency WHERE user_id=5",Integer.class));
        assertNotNull(checkout.create(5,"new",request).id());
        assertEquals(first.id(), checkout.create(4,"prior",request).id());
    }

    @Test void stockFailureRollsBackAllKeysAndCarts() {
        db.update("UPDATE foods SET stock_quantity=0 WHERE id=14");
        var commands = List.of(new CheckoutCommand(5,request),new CheckoutCommand(4,request));
        var keys = Map.of(4L,"a",5L,"a");
        int before=stock(1);
        assertEquals("INSUFFICIENT_STOCK",assertThrows(BusinessException.class,
                () -> checkout.createBatch(commands,keys)).code());
        assertEquals(0,db.queryForObject("SELECT COUNT(*) FROM checkout_idempotency",Integer.class));
        assertEquals(before,stock(1));
        assertEquals(2,inCart(4,1));
        assertEquals(1,inCart(5,7));
        db.update("UPDATE foods SET stock_quantity=10 WHERE id=14");
        var created=checkout.createBatch(commands,keys);
        assertEquals(created,checkout.createBatch(commands,keys));
        assertEquals(before-2,stock(1));
    }

    @Test void concurrentBatchesWithSameKeysProduceOneOrderPerCustomer() throws Exception {
        var a = new CheckoutCommand(4,request);
        var b = new CheckoutCommand(5,request);
        var keys = Map.of(4L,"retry",5L,"retry");
        int before=stock(1);
        var start=new CountDownLatch(1);
        try(var pool=Executors.newFixedThreadPool(2)) {
            var one=pool.submit(() -> {start.await();return checkout.createBatch(List.of(a,b),keys);});
            var two=pool.submit(() -> {start.await();return checkout.createBatch(List.of(b,a),keys);});
            start.countDown();
            assertEquals(one.get(20,TimeUnit.SECONDS),two.get(20,TimeUnit.SECONDS).reversed());
        }
        assertEquals(before-2,stock(1));
        assertEquals(2, db.queryForObject("SELECT COUNT(*) FROM checkout_idempotency WHERE order_id IS NOT NULL",Integer.class));
    }
}
