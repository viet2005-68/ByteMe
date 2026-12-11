package org.example.dto;

import java.util.List;
import java.util.function.Function;

public record PageResult<T>(List<T> content, long totalElements) {
    public <R> PageResult<R> map(Function<T, R> mapper) {
        return new PageResult<>(content.stream().map(mapper).toList(), totalElements);
    }
}
