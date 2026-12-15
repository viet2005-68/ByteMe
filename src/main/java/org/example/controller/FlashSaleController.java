package org.example.controller;

import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.example.common.CurrentUser;
import org.example.common.PageQuery;
import org.example.dto.CreateOrderRequest;
import org.example.dto.FlashSaleDto;
import org.example.dto.FlashSaleOrderResult;
import org.example.dto.FlashSaleSpec;
import org.example.service.FlashSaleService;
import org.example.shared.api.AuthenticatedUser;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.net.URI;
import java.util.List;
import java.util.UUID;

@RestController
@ConditionalOnProperty(prefix = "byteme.flash-sale", name = "messaging-enabled", havingValue = "true", matchIfMissing = true)
@RequestMapping(path = "/api", produces = MediaType.APPLICATION_JSON_VALUE)
@RequiredArgsConstructor
public class FlashSaleController {

    private final FlashSaleService sales;

    @GetMapping("/flash-sales")
    public ResponseEntity<List<FlashSaleDto>> active(@RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer size) {
        var response = ResponseEntity.ok().cacheControl(CacheControl.noStore());
        if (page == null && size == null) return response.body(sales.active());
        return PageResponse.withTotal(response, sales.active(PageQuery.from(page, size)));
    }

    @PostMapping("/flash-sales")
    public ResponseEntity<FlashSaleDto> create(@Valid @RequestBody FlashSaleSpec spec) {
        return ResponseEntity.status(201).cacheControl(CacheControl.noStore()).body(sales.create(spec));
    }

    @PostMapping("/flash-sales/{saleId}/order-requests")
    public ResponseEntity<FlashSaleOrderResult> submit(
            @AuthenticationPrincipal AuthenticatedUser user, @PathVariable UUID saleId,
            @RequestHeader(value = "Idempotency-Key", required = false) String key,
            @Valid @RequestBody CreateOrderRequest fulfillment) {
        var result = sales.submit(saleId, CurrentUser.id(user), key, fulfillment);
        var location = URI.create("/api/flash-sale-order-requests/" + result.id());
        if (result.status() != FlashSaleOrderResult.Status.PENDING) {
            return ResponseEntity.ok().location(location).cacheControl(CacheControl.noStore()).body(result);
        }
        return ResponseEntity.accepted().location(location).header(HttpHeaders.RETRY_AFTER, "1")
                .cacheControl(CacheControl.noStore()).body(result);
    }

    @GetMapping("/flash-sale-order-requests/{id}")
    public ResponseEntity<FlashSaleOrderResult> result(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable UUID id) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(sales.result(id, CurrentUser.id(user)));
    }
}
