package org.example.controller;

import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.example.common.CurrentUser;
import org.example.dto.CheckoutKey;
import org.example.dto.CreateOrderRequest;
import org.example.dto.OrderDto;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.example.common.BusinessException;
import org.example.shared.api.Role;
import org.springframework.http.converter.HttpMessageNotWritableException;
import org.example.dto.StatusRequest;
import org.example.entity.OrderStatus;
import org.example.entity.OrderType;
import org.example.service.CheckoutCoordinator;
import org.example.service.OrderService;
import org.example.service.AsyncCheckoutService;
import org.example.service.CheckoutAdmission;
import org.example.service.IdempotentCheckoutService;
import org.springframework.beans.factory.annotation.Autowired;
import org.example.shared.api.AuthenticatedUser;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.net.URI;
import java.util.UUID;

@RestController
@RequestMapping(path = "/api/orders", produces = MediaType.APPLICATION_JSON_VALUE)
@RequiredArgsConstructor
public class OrderController {

    private final OrderService orderService;
    private final CheckoutCoordinator checkout;
    private final IdempotentCheckoutService idempotentCheckout;
    private final CheckoutAdmission checkoutAdmission;
    private final ObjectMapper json;
    private final EmployeeOrderPages employeeSummaries = new EmployeeOrderPages();

    private AsyncCheckoutService asyncCheckout;

    @Autowired(required = false)
    void setAsyncCheckout(AsyncCheckoutService asyncCheckout) {
        this.asyncCheckout = asyncCheckout;
    }

    @PostMapping
    public ResponseEntity<?> create(@AuthenticationPrincipal AuthenticatedUser user,
            @Valid @RequestBody CreateOrderRequest request,
            @RequestHeader(name = "Idempotency-Key", required = false) String key) {
        long customerId = CurrentUser.id(user);
        if (asyncCheckout != null) {
            UUID requestId;
            try {
                requestId = UUID.fromString(key == null ? "" : key);
            } catch (IllegalArgumentException invalid) {
                throw BusinessException.invalid("CHECKOUT_KEY_REQUIRED", "Idempotency-Key phải là UUID.");
            }
            var result = asyncCheckout.accept(customerId, requestId, request);
            return ResponseEntity.accepted().location(URI.create("/api/orders/checkout-requests/" + requestId))
                    .cacheControl(CacheControl.noStore()).body(result);
        }
        OrderDto order = key == null && checkout.enabled()
                ? checkout.submit(customerId, request)
                : checkoutAdmission.execute(() -> key == null ? checkout.submit(customerId, request)
                    : idempotentCheckout.create(customerId, key, request));
        // Return the new order's location.
        return ResponseEntity.created(URI.create("/api/orders/" + order.id()))
                .cacheControl(CacheControl.noStore()).body(order);
    }

    @GetMapping("/checkout-requests/{requestId}")
    public ResponseEntity<AsyncCheckoutService.Result> checkoutStatus(
            @AuthenticationPrincipal AuthenticatedUser user, @PathVariable UUID requestId) {
        if (asyncCheckout == null) {
            throw BusinessException.notFound("CHECKOUT_NOT_FOUND", "Không tìm thấy yêu cầu đặt đơn.");
        }
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(asyncCheckout.status(new CheckoutKey(CurrentUser.id(user), requestId)));
    }

    @GetMapping
    public ResponseEntity<?> list(@AuthenticationPrincipal AuthenticatedUser user,
            @RequestParam(required = false) OrderStatus status, @RequestParam(required = false) OrderType orderType,
            @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size,
            @RequestParam(defaultValue = "full") String view) {
        long userId = CurrentUser.id(user);
        if ("summary".equals(view)) {
            if (user.role() != Role.EMPLOYEE) {
                throw BusinessException.forbidden("FORBIDDEN", "Chỉ nhân viên được xem danh sách tóm tắt.");
            }
            byte[] body = employeeSummaries.get(status, orderType, page, size, () -> {
                try {
                    return json.writeValueAsBytes(orderService.listEmployeeSummaries(status, orderType, page, size));
                } catch (JsonProcessingException error) {
                    throw new HttpMessageNotWritableException("Could not write order summary page", error);
                }
            });
            return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                    .contentType(MediaType.APPLICATION_JSON).body(body);
        }
        if (!"full".equals(view)) {
            throw BusinessException.invalid("VALIDATION_ERROR", "view phải là full hoặc summary.");
        }
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(orderService.list(userId, user.role(), status, orderType, page, size));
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
