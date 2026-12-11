package org.example.consistency;

import org.example.common.BusinessException;
import org.example.entity.OrderStatus;
import org.example.service.OrderService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;

class OrderTransitionConcurrencyTest extends AbstractIntegrationTest {
    @Autowired OrderService orders;
    @Autowired PlatformTransactionManager manager;

    @Test void cancellationCannotBeOverwrittenByConfirmation() throws Exception {
        int before = stock(1);
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            Future<?>[] competing = new Future<?>[1];
            new TransactionTemplate(manager).executeWithoutResult(tx -> {
                orders.cancel(4, 1001);
                competing[0] = executor.submit(() -> orders.confirm(2, 1001));
                assertBlocked(competing[0]);
            });
            assertConflict(competing[0]);
            assertEquals("CANCELLED", db.queryForObject("SELECT status FROM orders WHERE id=1001", String.class));
            assertEquals(before + 2, stock(1));
        } finally { executor.shutdownNow(); }
    }

    @Test void customerCannotCancelAfterConfirmation() throws Exception {
        int before = stock(1);
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            Future<?>[] competing = new Future<?>[1];
            new TransactionTemplate(manager).executeWithoutResult(tx -> {
                orders.confirm(2, 1001);
                competing[0] = executor.submit(() -> orders.cancel(4, 1001));
                assertBlocked(competing[0]);
            });
            assertConflict(competing[0]);
            assertEquals("CONFIRMED", db.queryForObject("SELECT status FROM orders WHERE id=1001", String.class));
            assertEquals(before, stock(1));
        } finally { executor.shutdownNow(); }
    }

    private static void assertBlocked(Future<?> result) {
        assertThrows(TimeoutException.class, () -> result.get(500, TimeUnit.MILLISECONDS));
    }

    private static void assertConflict(Future<?> result) {
        var error = assertThrows(ExecutionException.class, () -> result.get(10, TimeUnit.SECONDS));
        assertInstanceOf(BusinessException.class, error.getCause());
        assertEquals("INVALID_ORDER_TRANSITION", ((BusinessException) error.getCause()).code());
    }
}
