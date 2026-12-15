package org.example.dto;

import java.util.List;

public record StaffQueueSlice(List<OrderSummary> content, int page, int size, boolean hasNext) {}
