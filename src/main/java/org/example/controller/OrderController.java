package org.example.controller;

import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.example.common.BusinessException;
import org.example.common.CurrentUser;
import org.example.common.ReadCoalescer;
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

    // Employees currently share a single restaurant. Never share customer reads.
    private record StaffQuery(String view, OrderStatus status, OrderType type, int page, int size) {}
    private final ReadCoalescer<StaffQuery, Object> staffReads = new ReadCoalescer<>();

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
        Object result;
        if (user.role() == Role.EMPLOYEE) {
            var key = new StaffQuery(view, status, orderType, page, size);
            result = staffReads.read(key, () -> switch (view) {
                case "full" -> orderService.list(userId, Role.EMPLOYEE, status, orderType, page, size);
                case "summary" -> orderService.listEmployeeSummaries(status, orderType, page, size);
                case "queue" -> orderService.employeeQueue(status, orderType, page, size);
                case "history" -> throw BusinessException.forbidden("FORBIDDEN", "Chỉ khách hàng được xem lịch sử cá nhân.");
                default -> throw invalidView();
            });
        } else if (user.role() == Role.CUSTOMER) {
            result = switch (view) {
                case "full" -> orderService.list(userId, user.role(), status, orderType, page, size);
                case "history" -> orderService.customerHistory(userId, status, orderType, page, size);
                case "summary", "queue" -> throw BusinessException.forbidden("FORBIDDEN", "Chỉ nhân viên được xem hàng đợi.");
                default -> throw invalidView();
            };
        } else {
            throw BusinessException.forbidden("FORBIDDEN", "Không có quyền xem danh sách đơn.");
        }
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(result);
    }

    private static BusinessException invalidView() {
        return BusinessException.invalid("VALIDATION_ERROR", "view phải là full, history, summary hoặc queue.");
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
