package org.example.dto;

import java.util.List;

public record OrderHistorySlice(List<OrderHistoryEntry> content, int page, int size, boolean hasNext) {}
