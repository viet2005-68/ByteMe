package org.example.controller;

import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.example.common.BusinessException;
import org.example.common.PageQuery;
import org.example.common.ReadCoalescer;
import org.example.dto.PageResult;
import org.example.dto.FoodDto;
import org.example.dto.FoodRequest;
import org.example.service.FoodService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/foods")
@RequiredArgsConstructor
public class FoodController {

    private final FoodService foodService;

    @GetMapping
    public ResponseEntity<List<FoodDto>> getFoods(@RequestParam(required = false) Long categoryId,
            @RequestParam(required = false) Integer page, @RequestParam(required = false) Integer size) {
        if (page == null && size == null) return ResponseEntity.ok(foodService.getActiveFoods(categoryId));
        return PageResponse.withTotal(ResponseEntity.ok(), foodService.getActiveFoods(categoryId, PageQuery.from(page, size)));
    }

    @GetMapping("/{id}")
    public ResponseEntity<FoodDto> getFoodById(@PathVariable Long id) {
        return ResponseEntity.ok(foodService.getFoodById(id));
    }

    private record Search(String term, Long categoryId, String match, PageQuery page) {}
    private final ReadCoalescer<Search, PageResult<FoodDto>> searches = new ReadCoalescer<>();

    @GetMapping("/search")
    public ResponseEntity<List<FoodDto>> searchFoods(
            @RequestParam String q, @RequestParam(defaultValue = "contains") String match,
            @RequestParam(required = false) Long categoryId,
            @RequestParam(required = false) Integer page, @RequestParam(required = false) Integer size) {
        PageQuery pagination = page == null && size == null ? null : PageQuery.from(page, size);
        var key = new Search(q.trim(), categoryId, match, pagination);
        var result = searches.read(key, () -> switch (match) {
            case "words" -> foodService.searchWords(q, categoryId, pagination);
            case "contains" -> {
                if (pagination != null) yield foodService.searchFoods(q, categoryId, pagination);
                var content = foodService.searchFoods(q, categoryId);
                yield new PageResult<>(content, content.size());
            }
            default -> throw BusinessException.invalid("VALIDATION_ERROR", "match phải là contains hoặc words.");
        });
        return pagination == null ? ResponseEntity.ok(result.content()) : PageResponse.withTotal(ResponseEntity.ok(), result);
    }

    @PostMapping
    public ResponseEntity<FoodDto> createFood(@Valid @RequestBody FoodRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED).body(foodService.createFood(request));
    }

    @PutMapping("/{id}")
    public ResponseEntity<FoodDto> updateFood(@PathVariable Long id, @Valid @RequestBody FoodRequest request) {
        return ResponseEntity.ok(foodService.updateFood(id, request));
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Void> deleteFood(@PathVariable Long id) {
        foodService.deleteFood(id);
        return ResponseEntity.noContent().build();
    }
}
