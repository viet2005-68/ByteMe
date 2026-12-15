package org.example;

import org.example.common.BusinessException;
import org.example.common.ServiceBusyException;
import org.example.dto.CreateOrderRequest;
import org.example.dto.OrderDto;
import org.example.entity.OrderType;
import org.example.entity.PaymentMethod;
import org.example.service.CheckoutCoordinator;
import org.example.service.OrderService;
import org.example.service.IdempotentCheckoutService;
import org.example.service.OrderService.CheckoutCommand;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.*;

/** ADR-07: hành vi của bộ đặt đơn theo lô, với OrderService giả lập. */
class CheckoutCoordinatorTest {
    static final CreateOrderRequest REQUEST = new CreateOrderRequest(OrderType.DINE_IN, "B05", null, null, null,
            PaymentMethod.CASH, null);

    final OrderService orders = mock(OrderService.class);
    final IdempotentCheckoutService keyed = mock(IdempotentCheckoutService.class);
    final ExecutorService clients = Executors.newCachedThreadPool();
    CheckoutCoordinator coordinator;

    static OrderDto order(long id, long customerId) {
        return new OrderDto(id, customerId, OrderType.DINE_IN, null, "B05", null, null, null, PaymentMethod.CASH,
                null, null, null, null, null, null, null, List.of(), null);
    }

    CheckoutCoordinator start(int maxBatch, int maxQueue, Duration maxWait) {
        coordinator = new CheckoutCoordinator(orders, keyed, true, 1, maxBatch, maxQueue, maxWait);
        ReflectionStart.start(coordinator);
        return coordinator;
    }

    @AfterEach void stop() {
        if (coordinator != null) ReflectionStart.stop(coordinator);
        clients.shutdownNow();
    }

    /** Cho luồng xử lý (1 luồng) kẹt ở đơn đầu tiên, để các đơn sau dồn lại thành một lô. */
    CountDownLatch blockFirstCreate() {
        CountDownLatch release = new CountDownLatch(1);
        when(orders.validate(any())).thenAnswer(c -> c.getArgument(0));
        when(orders.create(eq(1L), any())).thenAnswer(c -> { release.await(5, TimeUnit.SECONDS); return order(1, 1); });
        return release;
    }

    Future<OrderDto> submitAsync(long customerId) {
        return clients.submit(() -> coordinator.submit(customerId, REQUEST));
    }

    void awaitQueued(int n) throws InterruptedException {
        for (int i = 0; i < 200 && coordinator.queued() < n; i++) Thread.sleep(10);
        assertEquals(n, coordinator.queued());
    }

    @Test void waitingOrdersOfDifferentCustomersAreCommittedInOneBatch() throws Exception {
        CountDownLatch release = blockFirstCreate();
        List<List<Long>> batches = new CopyOnWriteArrayList<>();
        when(orders.createBatch(anyList())).thenAnswer(c -> {
            List<CheckoutCommand> cmds = c.getArgument(0);
            batches.add(cmds.stream().map(CheckoutCommand::customerId).toList());
            return cmds.stream().map(cmd -> order(100 + cmd.customerId(), cmd.customerId())).toList();
        });
        start(32, 100, Duration.ofSeconds(5));

        Future<OrderDto> first = submitAsync(1);
        Thread.sleep(100);
        List<Future<OrderDto>> rest = new ArrayList<>();
        for (long c = 2; c <= 6; c++) rest.add(submitAsync(c));
        awaitQueued(5);
        release.countDown();

        assertEquals(1L, first.get(5, TimeUnit.SECONDS).id());
        for (int i = 0; i < rest.size(); i++) assertEquals(102L + i, rest.get(i).get(5, TimeUnit.SECONDS).id());
        assertEquals(1, batches.size());
        assertEquals(List.of(2L, 3L, 4L, 5L, 6L), batches.get(0).stream().sorted().toList());
        assertEquals(1, coordinator.batchCount());
        assertEquals(5, coordinator.batchedOrderCount());
        verify(orders, times(1)).create(anyLong(), any()); // chỉ đơn đầu tiên (lô 1 đơn) đi đường cũ
    }

    @Test void failedBatchIsRetriedOrderByOrderSoEachCustomerGetsOwnResult() throws Exception {
        CountDownLatch release = blockFirstCreate();
        when(orders.createBatch(anyList())).thenThrow(BusinessException.conflict("INSUFFICIENT_STOCK", "hết"));
        when(orders.create(eq(2L), any())).thenReturn(order(2, 2));
        when(orders.create(eq(3L), any())).thenThrow(BusinessException.conflict("INSUFFICIENT_STOCK", "hết"));
        when(orders.create(eq(4L), any())).thenThrow(BusinessException.invalid("EMPTY_CART", "rỗng"));
        start(32, 100, Duration.ofSeconds(5));

        Future<OrderDto> first = submitAsync(1);
        Thread.sleep(100);
        Future<OrderDto> c2 = submitAsync(2), c3 = submitAsync(3), c4 = submitAsync(4);
        awaitQueued(3);
        release.countDown();

        first.get(5, TimeUnit.SECONDS);
        assertEquals(2L, c2.get(5, TimeUnit.SECONDS).id());
        assertEquals("INSUFFICIENT_STOCK", businessCode(c3));
        assertEquals("EMPTY_CART", businessCode(c4));
        assertEquals(1, coordinator.fallbackCount());
    }

    @Test void failedMixedBatchFallsBackWithoutDroppingKeys() throws Exception {
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        when(orders.validate(any())).thenReturn(REQUEST);
        when(orders.create(1L, REQUEST)).thenAnswer(call -> {
            entered.countDown();
            release.await(5, TimeUnit.SECONDS);
            return order(1, 1);
        });
        when(keyed.createBatch(anyList(), anyMap())).thenThrow(
                BusinessException.conflict("IDEMPOTENCY_KEY_REUSED", "conflict"));
        when(keyed.create(2L,"retry",REQUEST)).thenReturn(order(42,2));
        when(keyed.create(3L,"conflict",REQUEST)).thenThrow(
                BusinessException.conflict("IDEMPOTENCY_KEY_REUSED", "conflict"));
        when(orders.create(4L, REQUEST)).thenReturn(order(44,4));
        start(32,100,Duration.ofSeconds(5));
        var first = submitAsync(1);
        assertTrue(entered.await(5, TimeUnit.SECONDS));
        var retry = clients.submit(() -> coordinator.submitKeyed(2,"retry",REQUEST));
        var conflict = clients.submit(() -> coordinator.submitKeyed(3,"conflict",REQUEST));
        var ordinary = submitAsync(4);
        awaitQueued(3);
        release.countDown();
        first.get(5,TimeUnit.SECONDS);
        assertEquals(42L,retry.get(5,TimeUnit.SECONDS).id());
        assertEquals("IDEMPOTENCY_KEY_REUSED",businessCode(conflict));
        assertEquals(44L,ordinary.get(5,TimeUnit.SECONDS).id());
        assertEquals(1,coordinator.fallbackCount());
        verify(keyed).createBatch(anyList(),eq(Map.of(2L,"retry",3L,"conflict")));
        verify(orders,never()).create(eq(2L),any());
    }

    @Test void secondOrderOfSameCustomerGoesToALaterBatch() throws Exception {
        CountDownLatch release = blockFirstCreate();
        List<List<Long>> batches = new CopyOnWriteArrayList<>();
        Map<Long, Integer> seen = new ConcurrentHashMap<>();
        when(orders.createBatch(anyList())).thenAnswer(c -> {
            List<CheckoutCommand> cmds = c.getArgument(0);
            batches.add(cmds.stream().map(CheckoutCommand::customerId).toList());
            return cmds.stream().map(cmd -> order(seen.merge(cmd.customerId(), 1, Integer::sum), cmd.customerId())).toList();
        });
        when(orders.create(eq(7L), any())).thenReturn(order(77, 7));
        start(32, 100, Duration.ofSeconds(5));

        Future<OrderDto> first = submitAsync(1);
        Thread.sleep(100);
        Future<OrderDto> a = submitAsync(7);
        awaitQueued(1);
        Future<OrderDto> b = submitAsync(8);
        awaitQueued(2);
        Future<OrderDto> again = submitAsync(7);
        awaitQueued(3);
        release.countDown();

        first.get(5, TimeUnit.SECONDS);
        a.get(5, TimeUnit.SECONDS);
        b.get(5, TimeUnit.SECONDS);
        again.get(5, TimeUnit.SECONDS);
        assertEquals(List.of(7L, 8L), batches.get(0).stream().sorted().toList(), "lô đầu không được chứa hai đơn của khách 7");
        for (List<Long> batch : batches) assertEquals(batch.size(), batch.stream().distinct().count());
    }

    @Test void fullQueueAndLongWaitAnswerBusyAndAbandonedOrderIsNeverPlaced() throws Exception {
        CountDownLatch release = blockFirstCreate();
        start(32, 1, Duration.ofMillis(300));

        Future<OrderDto> first = submitAsync(1);
        Thread.sleep(100);
        Future<OrderDto> queued = submitAsync(2);
        awaitQueued(1);
        ServiceBusyException full = assertThrows(ServiceBusyException.class, () -> coordinator.submit(3, REQUEST));
        assertEquals("CHECKOUT_BUSY", full.code());
        // Đơn 2 chờ trong hàng quá 300 ms -> 503, và không bao giờ được đặt sau đó.
        var timeout = assertThrows(java.util.concurrent.ExecutionException.class, () -> queued.get(5, TimeUnit.SECONDS));
        assertInstanceOf(ServiceBusyException.class, timeout.getCause());
        release.countDown();
        first.get(5, TimeUnit.SECONDS);
        Thread.sleep(300);
        verify(orders, never()).create(eq(2L), any());
        verify(orders, never()).createBatch(anyList());
        assertEquals(2, coordinator.rejectedCount());
    }

    @Test void invalidRequestIsRejectedBeforeQueueing() {
        when(orders.validate(any())).thenThrow(BusinessException.invalid("VALIDATION_ERROR", "thiếu bàn"));
        start(32, 10, Duration.ofSeconds(1));
        assertThrows(BusinessException.class, () -> coordinator.submit(1, REQUEST));
        assertEquals(0, coordinator.queued());
        verify(orders, never()).create(anyLong(), any());
    }

    @Test void disabledCallsServiceDirectly() {
        when(orders.create(5L, REQUEST)).thenReturn(order(9, 5));
        coordinator = new CheckoutCoordinator(orders, keyed, false, 1, 32, 10, Duration.ofSeconds(1));
        ReflectionStart.start(coordinator);
        assertEquals(9L, coordinator.submit(5, REQUEST).id());
        verify(orders, never()).validate(any());
    }

    static String businessCode(Future<?> f) {
        var e = assertThrows(java.util.concurrent.ExecutionException.class, () -> f.get(5, TimeUnit.SECONDS));
        return ((BusinessException) e.getCause()).code();
    }

    /** start()/stop() là package-private (Spring gọi qua @PostConstruct/@PreDestroy). */
    static final class ReflectionStart {
        static void start(CheckoutCoordinator c) { invoke(c, "start"); }
        static void stop(CheckoutCoordinator c) { invoke(c, "stop"); }
        private static void invoke(CheckoutCoordinator c, String name) {
            try {
                var m = CheckoutCoordinator.class.getDeclaredMethod(name);
                m.setAccessible(true);
                m.invoke(c);
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException(e);
            }
        }
    }
}
