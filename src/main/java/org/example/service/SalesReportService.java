package org.example.service;

import lombok.RequiredArgsConstructor;
import org.example.common.BusinessException;
import org.example.common.PageQuery;
import org.example.dto.DailySalesDto;
import org.example.dto.PageResult;
import org.example.repository.SalesReportRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.List;

@Service
@RequiredArgsConstructor
public class SalesReportService {

    private final SalesReportRepository reports;

    @Transactional
    public void projectCompletedOrder(long orderId) {
        var order = reports.findCompletedOrder(orderId);
        if (reports.recordOnce(orderId, order)) reports.addToDay(order);
    }

    @Transactional(readOnly = true)
    public List<DailySalesDto> daily(LocalDate from, LocalDate to) {
        requireDateRange(from, to);
        return reports.findDays(from, to);
    }

    @Transactional(readOnly = true)
    public PageResult<DailySalesDto> daily(LocalDate from, LocalDate to, PageQuery pagination) {
        requireDateRange(from, to);
        return reports.findDays(from, to, pagination);
    }

    private static void requireDateRange(LocalDate from, LocalDate to) {
        if (from.getYear() < 1000 || to.getYear() > 9999 || from.isAfter(to) || ChronoUnit.DAYS.between(from, to) >= 366) {
            throw BusinessException.invalid("VALIDATION_ERROR", "Khoảng thời gian phải hợp lệ và có tối đa 366 ngày.");
        }
    }
}
