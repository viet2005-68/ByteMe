package org.example.service;

import lombok.RequiredArgsConstructor;
import org.example.common.BusinessException;
import org.example.dto.CreateOrderRequest;
import org.example.dto.OrderDto;
import org.example.repository.CheckoutIdempotencyRepository;
import org.example.shared.api.Role;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.regex.Pattern;

@Service
@RequiredArgsConstructor
public class IdempotentCheckoutService {
    private static final Pattern KEY = Pattern.compile("[!-~]{1,128}");
    private final CheckoutIdempotencyRepository idempotency;
    private final OrderService orders;

    @Transactional
    public OrderDto create(long customerId, String key, CreateOrderRequest request) {
        if (key == null || !KEY.matcher(key).matches())
            throw BusinessException.invalid("INVALID_IDEMPOTENCY_KEY", "Idempotency-Key phải có từ 1 đến 128 ký tự ASCII hiển thị.");
        CreateOrderRequest normalized = OrderService.applyOrderTypeRules(request);
        var claim = idempotency.claim(customerId, key, normalized);
        if (!claim.request().equals(normalized))
            throw BusinessException.conflict("IDEMPOTENCY_KEY_REUSED", "Idempotency-Key đã dùng cho yêu cầu khác.");
        if (claim.orderId() != null) return orders.get(customerId, Role.CUSTOMER, claim.orderId());
        OrderDto result = orders.create(customerId, normalized);
        idempotency.complete(customerId, key, result.id());
        return result;
    }
}
