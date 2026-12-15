package org.example;

import org.example.common.CheckoutBusyException;
import org.example.dto.CreateOrderRequest;
import org.example.entity.OrderType;
import org.example.entity.PaymentMethod;
import org.example.service.CheckoutAdmission;
import org.junit.jupiter.api.Test;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import static org.junit.jupiter.api.Assertions.*;
import static org.awaitility.Awaitility.await;

class CheckoutFlightTest {
    @Test void onlySameCustomerKeyAndPayloadJoinAndRetryCanStartFresh() throws Exception {
        var admission = new CheckoutAdmission(1, 0, Duration.ZERO);
        var request = CheckoutCoordinatorTest.REQUEST;
        var other = new CreateOrderRequest(OrderType.DINE_IN,"B06",null,null,null,PaymentMethod.CASH,null);
        var started = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var dto = CheckoutCoordinatorTest.order(101, 1);
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var first = executor.submit(() -> admission.executeKeyed(1,"x",request,() -> {
                started.countDown();
                try { assertTrue(release.await(10,TimeUnit.SECONDS)); }
                catch (InterruptedException ex) { throw new AssertionError(ex); }
                return dto;
            }));
            try {
                assertTrue(started.await(5,TimeUnit.SECONDS));
                var second = executor.submit(() -> admission.executeKeyed(1,"x",request,() -> fail("ran twice")));
                await().atMost(Duration.ofSeconds(5)).until(() -> admission.joinedCount()==1);
                assertThrows(CheckoutBusyException.class, () -> admission.executeKeyed(2,"x",request,() -> null));
                assertThrows(CheckoutBusyException.class, () -> admission.executeKeyed(1,"y",request,() -> null));
                assertThrows(CheckoutBusyException.class, () -> admission.executeKeyed(1,"x",other,() -> null));
                release.countDown();
                assertSame(dto,first.get());
                assertSame(dto,second.get());
            } finally { release.countDown(); }
        }
        assertThrows(IllegalStateException.class, () -> admission.executeKeyed(1,"x",request,() -> { throw new IllegalStateException(); }));
        assertNull(admission.executeKeyed(1,"x",request,() -> null));
    }
}
