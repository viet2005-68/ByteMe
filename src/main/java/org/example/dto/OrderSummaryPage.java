package org.example.dto;

import java.util.List;

public record OrderSummaryPage(List<OrderSummary> content, int page, int size, long totalElements) {}
