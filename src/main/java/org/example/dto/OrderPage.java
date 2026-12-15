package org.example.dto;

import java.util.List;

public record OrderPage<T>(List<T> content, int page, int size, long totalElements) {}
