package org.example.service;

import lombok.RequiredArgsConstructor;
import org.example.common.BusinessException;
import org.example.common.PageQuery;
import org.example.dto.CreateOrderRequest;
import org.example.dto.FlashSaleDto;
import org.example.dto.FlashSaleOrderResult;
import org.example.dto.FlashSaleSpec;
import org.example.dto.PageResult;
import org.example.repository.FlashSaleRepository;
import org.example.repository.FlashSaleRepository.StoredRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;

@Service
@RequiredArgsConstructor
public class FlashSaleService {

    private static final Pattern IDEMPOTENCY_KEY = Pattern.compile("[!-~]{1,128}");

    private final FlashSaleRepository sales;
    private final FoodService foods;
    private final OrderService orders;
    private final OrderEventPublisher orderEvents;
    private final Clock clock;

    @Transactional
    public FlashSaleDto create(FlashSaleSpec spec) {
        Instant start = spec.startsAt().truncatedTo(ChronoUnit.MICROS);
        Instant end = spec.endsAt().truncatedTo(ChronoUnit.MICROS);
        if (!end.isAfter(start) || !end.isAfter(now())) {
            throw BusinessException.invalid("INVALID_SALE_WINDOW", "Thời điểm kết thúc sale phải sau thời điểm bắt đầu và hiện tại.");
        }
        if (spec.salePrice().compareTo(foods.getAvailableFood(spec.foodId()).price()) >= 0) {
            throw BusinessException.invalid("INVALID_SALE_PRICE", "Giá sale phải thấp hơn giá hiện tại của món.");
        }
        var sale = new FlashSaleDto(UUID.randomUUID(), spec.foodId(), spec.salePrice(), spec.quota(), spec.quota(), start, end);
        sales.insertSale(sale);
        return sale;
    }

    @Transactional(readOnly = true)
    public List<FlashSaleDto> active() {
        return sales.findActive(now());
    }

    @Transactional(readOnly = true)
    public PageResult<FlashSaleDto> active(PageQuery pagination) {
        return sales.findActive(now(), pagination);
    }

    // A competing submission may insert the same key after the first read.
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public FlashSaleOrderResult submit(UUID saleId, long customerId, String key, CreateOrderRequest request) {
        Instant receivedAt = now();
        if (key == null || !IDEMPOTENCY_KEY.matcher(key).matches()) {
            throw BusinessException.invalid("INVALID_IDEMPOTENCY_KEY", "Idempotency-Key phải có từ 1 đến 128 ký tự ASCII hiển thị.");
        }
        var fulfillment = OrderService.applyOrderTypeRules(request);
        var existing = sales.findRequest(saleId, customerId, key);
        if (existing.isPresent()) return replay(existing.get(), fulfillment);

        var sale = sales.findSale(saleId).orElseThrow(
                () -> BusinessException.notFound("FLASH_SALE_NOT_FOUND", "Không tìm thấy chương trình flash sale."));
        if (receivedAt.isBefore(sale.startsAt()) || !receivedAt.isBefore(sale.endsAt())) {
            throw BusinessException.conflict("FLASH_SALE_CLOSED", "Flash sale đang ngoài khung giờ nhận yêu cầu.");
        }

        UUID id = UUID.randomUUID();
        sales.insertRequestIfAbsent(id, saleId, customerId, key, fulfillment, receivedAt);
        var stored = sales.findRequest(saleId, customerId, key).orElseThrow();
        if (id.equals(stored.result().id())) sales.addToOutbox(id);
        return replay(stored, fulfillment);
    }

    @Transactional(readOnly = true)
    public FlashSaleOrderResult result(UUID id, long customerId) {
        return sales.findResult(id, customerId).orElseThrow(
                () -> BusinessException.notFound("FLASH_SALE_REQUEST_NOT_FOUND", "Không tìm thấy yêu cầu mua flash sale."));
    }

    @Transactional
    public void process(UUID requestId) {
        var stored = sales.lockRequest(requestId);
        if (stored.isEmpty() || stored.get().result().status() != FlashSaleOrderResult.Status.PENDING) return;

        var request = stored.get();
        var sale = sales.lockSale(request.result().saleId()).orElseThrow();
        if (sale.remaining() == 0) {
            sales.reject(requestId, "SOLD_OUT");
            orderEvents.recordFlashSaleResult(request.customerId(), requestId, null, "SOLD_OUT");
            return;
        }

        // The sale window was checked at admission. Processing can finish after it closes.
        var orderId = orders.createFlashSaleOrder(request.customerId(), request.fulfillment(), sale.foodId(), sale.salePrice());
        if (orderId.isEmpty()) {
            sales.reject(requestId, "FOOD_UNAVAILABLE");
            orderEvents.recordFlashSaleResult(request.customerId(), requestId, null, "FOOD_UNAVAILABLE");
            return;
        }
        sales.decrementRemaining(sale.id());
        sales.succeed(requestId, orderId.get());
        orderEvents.recordFlashSaleResult(request.customerId(), requestId, orderId.get(), null);
    }

    private static FlashSaleOrderResult replay(StoredRequest stored, CreateOrderRequest fulfillment) {
        if (!stored.fulfillment().equals(fulfillment)) {
            throw BusinessException.conflict("IDEMPOTENCY_KEY_REUSED", "Idempotency-Key đã dùng cho yêu cầu khác.");
        }
        return stored.result();
    }

    private Instant now() {
        return clock.instant().truncatedTo(ChronoUnit.MICROS);
    }
}
