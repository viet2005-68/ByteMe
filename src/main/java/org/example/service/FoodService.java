package org.example.service;

import lombok.RequiredArgsConstructor;
import io.micrometer.core.instrument.MeterRegistry;
import org.example.common.BusinessException;
import org.example.common.PageQuery;
import org.example.dto.FoodDto;
import org.example.dto.FoodRequest;
import org.example.dto.PageResult;
import org.example.entity.Food;
import org.example.repository.CategoryRepository;
import org.example.repository.FoodRepository;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class FoodService {

    private static final String ACTIVE = "ACTIVE";

    private final FoodRepository foodRepository;
    private final CategoryRepository categoryRepository;
    private final ApplicationEventPublisher events;
    private final MeterRegistry meters;

    public record FoodMenuChanged(long foodId, long previousCategoryId, long currentCategoryId) {
        public FoodMenuChanged(long foodId, long categoryId) {
            this(foodId, categoryId, categoryId);
        }
    }

    @Transactional(readOnly = true)
    @Cacheable(cacheNames = "menuLists", key = "#p0 == null ? 'all' : #p0", sync = true)
    public List<FoodDto> getActiveFoods(Long categoryId) {
        if (categoryId != null) requireCategory(categoryId);
        return foodRepository.findActive(categoryId).stream().map(FoodDto::fromEntity).toList();
    }

    @Transactional(readOnly = true)
    @Cacheable(cacheNames = "menuPages",
            key = "(#p0 == null ? 'all' : #p0.toString()) + ':' + #p1.page() + ':' + #p1.size()",
            unless = "#result.content().isEmpty()")
    public PageResult<FoodDto> getActiveFoods(Long categoryId, PageQuery pagination) {
        if (categoryId != null) requireCategory(categoryId);
        return foodRepository.findActive(categoryId, pagination).map(FoodDto::fromEntity);
    }

    @Transactional(readOnly = true)
    @Cacheable(cacheNames = "menuDetails", sync = true)
    public FoodDto getFoodById(Long id) {
        Food food = findFood(id);
        if (!ACTIVE.equals(food.getStatus())) {
            throw foodNotFound();
        }
        return FoodDto.fromEntity(food);
    }

    @Transactional(readOnly = true)
    public List<FoodDto> searchFoods(String keyword, Long categoryId) {
        String escaped = escapeLike(searchKeyword(keyword, categoryId));
        return foodRepository.searchActive(escaped, categoryId).stream().map(FoodDto::fromEntity).toList();
    }

    @Transactional(readOnly = true)
    public PageResult<FoodDto> searchFoods(String keyword, Long categoryId, PageQuery pagination) {
        String escaped = escapeLike(searchKeyword(keyword, categoryId));
        return foodRepository.searchActive(escaped, categoryId, pagination).map(FoodDto::fromEntity);
    }

    @Transactional(readOnly = true)
    public PageResult<FoodDto> searchWords(String keyword, Long categoryId, PageQuery pagination) {
        String term = searchKeyword(keyword, categoryId);
        return foodRepository.searchWords(term, categoryId, pagination).map(FoodDto::fromEntity);
    }

    private String searchKeyword(String keyword, Long categoryId) {
        if (keyword == null || keyword.trim().isEmpty() || keyword.trim().length() > 100) {
            throw BusinessException.invalid("VALIDATION_ERROR", "Từ khóa phải có từ 1 đến 100 ký tự.");
        }

        if (categoryId != null) requireCategory(categoryId);
        return keyword.trim();
    }

    @Transactional
    public FoodDto createFood(FoodRequest request) {
        requireCategory(request.categoryId());

        String name = request.name().trim();
        if (foodRepository.existsByName(name)) {
            throw duplicateName();
        }

        Food food = Food.builder()
                .categoryId(request.categoryId())
                .name(name)
                .description(request.description())
                .price(request.price())
                .imageUrl(request.imageUrl())
                .stockQuantity(request.stockQuantity() != null ? request.stockQuantity() : 0)
                .status(request.status() != null ? request.status() : ACTIVE)
                .build();
        Food saved = foodRepository.save(food);
        events.publishEvent(new FoodMenuChanged(saved.getId(), saved.getCategoryId()));
        return FoodDto.fromEntity(saved);
    }

    @Transactional
    public FoodDto updateFood(Long id, FoodRequest request) {
        Food food = findFood(id);
        requireCategory(request.categoryId());

        String name = request.name().trim();
        if (foodRepository.existsByNameAndIdNot(name, id)) {
            throw duplicateName();
        }

        long previousCategoryId = food.getCategoryId();
        food.setCategoryId(request.categoryId());
        food.setName(name);
        food.setDescription(request.description());
        food.setPrice(request.price());
        food.setImageUrl(request.imageUrl());
        if (request.stockQuantity() != null) food.setStockQuantity(request.stockQuantity());
        if (request.status() != null) food.setStatus(request.status());
        events.publishEvent(new FoodMenuChanged(id, previousCategoryId, food.getCategoryId()));
        return FoodDto.fromEntity(food);
    }

    @Transactional
    public void deleteFood(Long id) {
        Food food = findFood(id);
        food.setStatus("INACTIVE");
        events.publishEvent(new FoodMenuChanged(id, food.getCategoryId()));
    }


    @Transactional(readOnly = true)
    public FoodDto getAvailableFood(long id) {
        Food food = findFood(id);
        requireActive(food);
        return FoodDto.fromEntity(food);
    }

    @Transactional(readOnly = true)
    public Map<Long, FoodDto> findByIds(Collection<Long> ids) {
        return foodRepository.findAllById(ids).stream()
                .map(FoodDto::fromEntity)
                .collect(Collectors.toMap(FoodDto::id, Function.identity()));
    }


    /**
     * Trừ kho cho cả giỏ trong transaction hiện tại và trả ảnh chụp tên/giá của từng món.
     * Duyệt theo mã món tăng dần (thứ tự khóa toàn cục, chống deadlock giữa các checkout).
     * Đường nhanh: một câu UPDATE có điều kiện cho mỗi món. Chỉ khi UPDATE không đổi dòng nào mới
     * rơi về đường chậm (khóa hàng rồi kiểm tra) để báo đúng lý do lỗi.
     * Ảnh chụp đọc SAU khi đã giữ khóa X trên mọi món, nên tên/giá khớp đúng thời điểm trừ kho.
     */
    @Transactional
    public Map<Long, FoodDto> reserveStock(Map<Long, Integer> quantities) {
        List<Long> ids = quantities.keySet().stream().sorted().toList();
        boolean recordedFirstLock = false;
        for (Long id : ids) {
            int quantity = quantities.get(id);
            long started = System.nanoTime();
            int updated;
            try {
                updated = foodRepository.decrementStock(id, quantity);
            } finally {
                meters.timer("byteme.checkout.stock.statement").record(System.nanoTime() - started, TimeUnit.NANOSECONDS);
            }
            if (updated == 0) {
                reserveStock(id, quantity);
            }
            if (!recordedFirstLock && TransactionSynchronizationManager.isSynchronizationActive()) {
                long acquired = System.nanoTime();
                TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                    @Override public void afterCompletion(int status) {
                        meters.timer("byteme.checkout.first.lock.held").record(System.nanoTime() - acquired, TimeUnit.NANOSECONDS);
                    }
                });
                recordedFirstLock = true;
            }
        }
        return foodRepository.findSnapshots(ids).stream()
                .collect(Collectors.toMap(FoodDto::id, Function.identity()));
    }

    @Transactional
    public FoodDto reserveStock(long id, int quantity) {
        // Đọc món khử khóa X: nhiều transaction cùng trừ kho một món được tuần tự hóa;
        // khóa được giữ đến khi commit, nên chèn order_items sau này không gây deadlock.
        Food food = foodRepository.findByIdForUpdate(id)
                .orElseThrow(FoodService::foodNotFound);
        requireActive(food);
        if (food.getStockQuantity() < quantity) {
            throw BusinessException.conflict("INSUFFICIENT_STOCK", "Món \"" + food.getName() + "\" không đủ tồn kho.");
        }
        return deductStock(food, quantity);
    }

    @Transactional
    public Optional<FoodDto> reserveFlashSalePortion(long foodId) {
        return foodRepository.findByIdForUpdate(foodId)
                .filter(food -> ACTIVE.equals(food.getStatus()) && food.getStockQuantity() > 0)
                .map(food -> deductStock(food, 1));
    }

    private FoodDto deductStock(Food food, int quantity) {
        food.setStockQuantity(food.getStockQuantity() - quantity);
        foodRepository.saveChanges(food); // flush ngay: trừ kho ghi vào CSDL trước khi chèn dòng đơn
        return FoodDto.fromEntity(food);
    }

    @Transactional
    public void releaseStock(long id, int quantity) {
        if (foodRepository.incrementStock(id, quantity) == 0) {
            throw foodNotFound();
        }
    }

    private Food findFood(long id) {
        return foodRepository.findById(id).orElseThrow(FoodService::foodNotFound);
    }

    private void requireCategory(Long categoryId) {
        if (!categoryRepository.existsById(categoryId)) {
            throw BusinessException.notFound("CATEGORY_NOT_FOUND", "Không tìm thấy danh mục.");
        }
    }

    private static void requireActive(Food food) {
        if (!ACTIVE.equals(food.getStatus())) {
            throw BusinessException.conflict("FOOD_UNAVAILABLE", "Món \"" + food.getName() + "\" đã ngừng bán.");
        }
    }

    private static BusinessException foodNotFound() {
        return BusinessException.notFound("FOOD_NOT_FOUND", "Không tìm thấy món ăn.");
    }

    private static BusinessException duplicateName() {
        return BusinessException.conflict("FOOD_NAME_CONFLICT", "Tên món ăn đã tồn tại trong thực đơn.");
    }

    private static String escapeLike(String keyword) {
        return keyword.replace("!", "!!").replace("%", "!%").replace("_", "!_");
    }
}
