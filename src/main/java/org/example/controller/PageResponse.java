package org.example.controller;

import org.example.dto.PageResult;
import org.springframework.http.ResponseEntity;

import java.util.List;

final class PageResponse {
    private PageResponse() {}

    static <T> ResponseEntity<List<T>> withTotal(ResponseEntity.BodyBuilder response, PageResult<T> page) {
        return response.header("X-Total-Count", Long.toString(page.totalElements())).body(page.content());
    }
}
