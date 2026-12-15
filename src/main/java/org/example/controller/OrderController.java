package org.example.controller;

import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.example.common.BusinessException;
import org.example.common.CurrentUser;
import org.example.dto.CreateOrderRequest;
import org.example.dto.OrderDto;
import org.example.dto.StatusRequest;
import org.example.entity.OrderStatus;
import org.example.entity.OrderType;
import org.example.service.CheckoutCoordinator;
import org.example.service.OrderService;
import org.example.service.IdempotentCheckoutService;
import org.example.service.CheckoutAdmission;
import org.example.shared.api.AuthenticatedUser;
import org.example.shared.api.Role;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.net.URI;

@RestController
@RequestMapping(path = "/api/orders", produces = MediaType.APPLICATION_JSON_VALUE)
@RequiredArgsConstructor
public class OrderController {

    private final OrderService orderService;
    private final CheckoutCoordinator checkout;
    private final IdempotentCheckoutService idempotentCheckout;
    private final CheckoutAdmission checkoutAdmission;

    @PostMapping
    public ResponseEntity<OrderDto> create(@AuthenticationPrincipal AuthenticatedUser user,
            @Valid @RequestBody CreateOrderRequest request,
            @RequestHeader(value = "Idempotency-Key", required = false) String key) {
        long customerId = CurrentUser.id(user);
        OrderDto order;
        if (key != null && checkout.enabled()) {
            order = checkoutAdmission.coalesce(customerId, key, request,
                    () -> checkout.submitKeyed(customerId, key, request));
        } else if (key != null) {
            order = checkoutAdmission.executeKeyed(customerId, key, request,
                    () -> idempotentCheckout.create(customerId, key, request));
        } else {
            order = checkout.enabled() ? checkout.submit(customerId, request)
                    : checkoutAdmission.execute(() -> checkout.submit(customerId, request));
        }
        // Return the new order's location.
        return ResponseEntity.created(URI.create("/api/orders/" + order.id()))
                .cacheControl(CacheControl.noStore()).body(order);
    }

    @GetMapping
    public ResponseEntity<?> list(@AuthenticationPrincipal AuthenticatedUser user,
            @RequestParam(required = false) OrderStatus status, @RequestParam(required = false) OrderType orderType,
            @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size,
            @RequestParam(defaultValue = "full") String view) {
        long userId = CurrentUser.id(user);
        var result = switch (view) {
            case "full" -> orderService.list(userId, user.role(), status, orderType, page, size);
            case "history" -> {
                if (user.role() != Role.CUSTOMER)
                    throw BusinessException.forbidden("FORBIDDEN", "Chỉ khách hàng được xem lịch sử cá nhân.");
                yield orderService.customerHistory(userId, status, orderType, page, size);
            }
            case "summary" -> {
                if (user.role() != Role.EMPLOYEE)
                    throw BusinessException.forbidden("FORBIDDEN", "Chỉ nhân viên được xem danh sách tóm tắt.");
                yield orderService.listEmployeeSummaries(status, orderType, page, size);
            }
            default -> throw BusinessException.invalid("VALIDATION_ERROR", "view phải là full, history hoặc summary.");
        };
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(result);
    }

    @GetMapping("/{orderId}")
    public ResponseEntity<OrderDto> get(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable long orderId) {
        return ok(orderService.get(CurrentUser.id(user), user.role(), orderId));
    }

    @DeleteMapping("/{orderId}")
    public ResponseEntity<OrderDto> cancel(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable long orderId) {
        return ok(orderService.cancel(CurrentUser.id(user), orderId));
    }

    @PostMapping("/{orderId}/confirm")
    public ResponseEntity<OrderDto> confirm(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable long orderId) {
        return ok(orderService.confirm(CurrentUser.id(user), orderId));
    }

    @PutMapping("/{orderId}/status")
    public ResponseEntity<OrderDto> updateStatus(@AuthenticationPrincipal AuthenticatedUser user,
            @PathVariable long orderId, @Valid @RequestBody StatusRequest request) {
        return ok(orderService.updateStatus(CurrentUser.id(user), orderId, request.status()));
    }

    private static ResponseEntity<OrderDto> ok(OrderDto order) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(order);
    }
}
