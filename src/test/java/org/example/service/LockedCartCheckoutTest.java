package org.example.service;

import org.example.common.BusinessException;
import org.example.dto.CreateOrderRequest;
import org.example.entity.Order;
import org.example.entity.OrderType;
import org.example.entity.PaymentMethod;
import org.example.repository.CheckoutItemsRepository;
import org.example.repository.CheckoutItemsRepository.Stock;
import org.example.repository.OrderRepository;
import org.example.service.CartService.CheckoutLine;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Clock;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class LockedCartCheckoutTest {
    private final OrderRepository orders = mock(OrderRepository.class);
    private final CartService carts = mock(CartService.class);
    private final CheckoutItemsRepository items = mock(CheckoutItemsRepository.class);
    private final OrderService service = new OrderService(orders, null, null, null, carts, null, null, Clock.systemUTC(), items);
    private final CreateOrderRequest request = new CreateOrderRequest(OrderType.DINE_IN, "A3", null, null,
            null, PaymentMethod.CASH, null);
    private final List<CheckoutLine> cart = List.of(new CheckoutLine(1, 9, 2), new CheckoutLine(2, 3, 1));
    private final Stock first = new Stock(3, "Trà", BigDecimal.TEN, 1, "ACTIVE");

    @BeforeEach
    void saveHeader() {
        when(orders.save(any())).thenReturn(Order.builder().id(20L).build());
    }

    @Test
    void locksSortedFoodIdsAndWritesAllQuantitiesForOneOrder() {
        var locked = Map.of(3L, first, 9L, new Stock(9, "Phở", BigDecimal.TEN, 2, "ACTIVE"));
        when(items.lockStock(List.of(3L, 9L))).thenReturn(locked);
        assertEquals(20L, service.createFromLockedCart(7, request, cart));
        verify(carts).clearCart(7);
        verifyNoMoreInteractions(carts);
        verify(items).insertAndDeduct(20L, Map.of(9L, 2, 3L, 1), locked);
    }

    @Test
    void reportsUnavailableInsufficientAndMissingFoodBeforeWritingAnyLine() {
        when(items.lockStock(List.of(3L, 9L)))
                .thenReturn(Map.of(3L, first, 9L, new Stock(9, "Phở", BigDecimal.TEN, 3, "INACTIVE")))
                .thenReturn(Map.of(3L, first, 9L, new Stock(9, "Phở", BigDecimal.TEN, 1, "ACTIVE")))
                .thenReturn(Map.of(3L, first));
        for (String code : List.of("FOOD_UNAVAILABLE", "INSUFFICIENT_STOCK", "FOOD_NOT_FOUND")) {
            var error = assertThrows(BusinessException.class, () -> service.createFromLockedCart(7, request, cart));
            assertEquals(code, error.code());
        }
        verify(items, never()).insertAndDeduct(anyLong(), any(), any());
    }

    @Test
    void emptyCartCreatesNoOrder() {
        var error = assertThrows(BusinessException.class, () -> service.createFromLockedCart(7, request, List.of()));
        assertEquals("EMPTY_CART", error.code());
        verifyNoInteractions(orders, carts, items);
    }
}
