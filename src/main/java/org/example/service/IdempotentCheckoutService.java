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
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.example.service.OrderService.CheckoutCommand;
import org.example.repository.CheckoutIdempotencyRepository.KeyRequest;

@Service
@RequiredArgsConstructor
public class IdempotentCheckoutService {
    private static final Pattern KEY = Pattern.compile("[!-~]{1,128}");
    private final CheckoutIdempotencyRepository idempotency;
    private final OrderService orders;

    static void validateKey(String key) {
        if (key == null || !KEY.matcher(key).matches())
            throw BusinessException.invalid("INVALID_IDEMPOTENCY_KEY", "Idempotency-Key phải có từ 1 đến 128 ký tự ASCII hiển thị.");
    }

    @Transactional
    public OrderDto create(long customerId, String key, CreateOrderRequest request) {
        validateKey(key);
        CreateOrderRequest normalized = OrderService.applyOrderTypeRules(request);
        var claim = idempotency.claim(customerId, key, normalized);
        if (!claim.request().equals(normalized))
            throw BusinessException.conflict("IDEMPOTENCY_KEY_REUSED", "Idempotency-Key đã dùng cho yêu cầu khác.");
        if (claim.orderId() != null) return orders.get(customerId, Role.CUSTOMER, claim.orderId());
        OrderDto result = orders.create(customerId, normalized);
        idempotency.complete(customerId, key, result.id());
        return result;
    }

    // One row per customer in a batch. A retry must not consume the customer's new cart.
    @Transactional
    public List<OrderDto> createBatch(List<CheckoutCommand> commands, Map<Long,String> keys) {
        var requests = new TreeMap<Long,KeyRequest>();
        var normalized = new ArrayList<CheckoutCommand>(commands.size());
        for (var c : commands) {
            var input = OrderService.applyOrderTypeRules(c.input());
            normalized.add(new CheckoutCommand(c.customerId(), input));
            if (keys.containsKey(c.customerId())) {
                var key = keys.get(c.customerId());
                validateKey(key);
                requests.put(c.customerId(), new KeyRequest(key, input));
            }
        }
        if (normalized.stream().map(CheckoutCommand::customerId).distinct().count() != commands.size()
                || requests.size() != keys.size()) throw new IllegalArgumentException("Invalid checkout batch");
        var claims = idempotency.claimBatch(requests);
        var fresh = new ArrayList<CheckoutCommand>();
        Map<Long, OrderDto> results = new HashMap<>();
        for (var c : normalized) {
            var claim = claims.get(c.customerId());
            if (claim != null && !claim.request().equals(c.input()))
                throw BusinessException.conflict("IDEMPOTENCY_KEY_REUSED", "Idempotency-Key đã dùng cho yêu cầu khác.");
            if (claim != null && claim.orderId() != null)
                results.put(c.customerId(), orders.get(c.customerId(), Role.CUSTOMER, claim.orderId()));
            else fresh.add(c);
        }
        var created = new TreeMap<Long, Long>();
        if (!fresh.isEmpty()) {
            for (var order : orders.createBatch(fresh)) {
                results.put(order.userId(), order);
                if (keys.containsKey(order.userId())) created.put(order.userId(), order.id());
            }
        }
        idempotency.completeBatch(created, keys);
        return normalized.stream().map(c -> java.util.Objects.requireNonNull(results.get(c.customerId()))).toList();
    }
}
