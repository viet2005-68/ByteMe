package org.example.controller;

import lombok.RequiredArgsConstructor;
import org.example.common.PageQuery;
import org.example.dto.DailySalesDto;
import org.example.service.SalesReportService;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.util.List;

@RestController
@ConditionalOnProperty(prefix = "byteme.sales-report", name = "enabled", havingValue = "true", matchIfMissing = true)
@RequiredArgsConstructor
public class SalesReportController {

    private final SalesReportService reports;

    @GetMapping(path = "/api/reports/sales/daily", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<List<DailySalesDto>> daily(
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(required = false) Integer page, @RequestParam(required = false) Integer size) {
        var response = ResponseEntity.ok().cacheControl(CacheControl.noStore());
        if (page == null && size == null) return response.body(reports.daily(from, to));
        return PageResponse.withTotal(response, reports.daily(from, to, PageQuery.from(page, size)));
    }
}
