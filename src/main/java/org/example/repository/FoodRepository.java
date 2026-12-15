package org.example.repository;

import jakarta.persistence.LockModeType;
import org.example.common.PageQuery;
import org.example.dto.FoodDto;
import org.example.dto.PageResult;
import org.example.entity.Food;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface FoodRepository extends JpaRepository<Food, Long> {
    @Query("""
            select f from Food f
            where f.status = 'ACTIVE' and (:categoryId is null or f.categoryId = :categoryId)
            order by f.id""")
    Page<Food> findActive(Long categoryId, Pageable pageable);

    default List<Food> findActive(Long categoryId) {
        return findActive(categoryId, Pageable.unpaged()).getContent();
    }

    default PageResult<Food> findActive(Long categoryId, PageQuery pagination) {
        return toResult(findActive(categoryId, PageRequest.of(pagination.page(), pagination.size())));
    }

    @Query("""
            select f from Food f
            where f.status = 'ACTIVE' and (:categoryId is null or f.categoryId = :categoryId)
              and (f.name like concat('%', :keyword, '%') escape '!'
                   or f.description like concat('%', :keyword, '%') escape '!')
            order by f.id""")
    Page<Food> searchActive(String keyword, Long categoryId, Pageable pageable);

    default List<Food> searchActive(String keyword, Long categoryId) {
        return searchActive(keyword, categoryId, Pageable.unpaged()).getContent();
    }

    default PageResult<Food> searchActive(String keyword, Long categoryId, PageQuery pagination) {
        return toResult(searchActive(keyword, categoryId, PageRequest.of(pagination.page(), pagination.size())));
    }

    String WORD_FILTER = """
             from foods f where f.status = 'ACTIVE'
             and (:categoryId is null or f.category_id = :categoryId)
             and match(f.name, f.description) against (:keyword in natural language mode)
            """;

    @Query(value = "select f.* " + WORD_FILTER + " order by f.id",
            countQuery = "select count(*) " + WORD_FILTER, nativeQuery = true)
    Page<Food> searchWords(String keyword, Long categoryId, Pageable pageable);

    default PageResult<Food> searchWords(String keyword, Long categoryId, PageQuery pagination) {
        Pageable request = pagination == null ? Pageable.unpaged() : PageRequest.of(pagination.page(), pagination.size());
        return toResult(searchWords(keyword, categoryId, request));
    }

    private static PageResult<Food> toResult(Page<Food> page) {
        return new PageResult<>(page.getContent(), page.getTotalElements());
    }

    boolean existsByName(String name);
    boolean existsByNameAndIdNot(String name, Long id);

    // Đọc món khử khóa X để nhiều transaction trừ kho cùng một món được tuần tự hóa
    // và không deadlock với chèn order_items (khóa S do FK) sau này.
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select f from Food f where f.id = :id")
    Optional<Food> findByIdForUpdate(Long id);

    // Pha 2 (ADR-05): trừ kho bằng MỘT câu UPDATE có điều kiện thay cho SELECT ... FOR UPDATE rồi
    // UPDATE toàn bộ cột. Khóa X trên hàng món được lấy ngay tại câu này và giữ tới commit, nên
    // không bán vượt kho; tăng version để admin sửa món đồng thời vẫn nhận 409 (ADR-03, E3).
    // Trả về 0 nếu món không còn ACTIVE, không đủ kho hoặc không tồn tại.
    @Modifying
    @Query("""
            update Food f set f.stockQuantity = f.stockQuantity - :quantity, f.version = f.version + 1
            where f.id = :id and f.status = 'ACTIVE' and f.stockQuantity >= :quantity""")
    int decrementStock(Long id, int quantity);

    // Hoàn kho khi hủy đơn: một câu UPDATE, áp dụng cả cho món đã ngừng bán.
    @Modifying
    @Query("update Food f set f.stockQuantity = f.stockQuantity + :quantity, f.version = f.version + 1 where f.id = :id")
    int incrementStock(Long id, int quantity);

    // Ảnh chụp món dạng DTO (không nạp entity vào persistence context) để lấy tên/giá cho dòng đơn.
    @Query("""
            select new org.example.dto.FoodDto(f.id, f.categoryId, f.name, f.description, f.price,
                                                f.imageUrl, f.stockQuantity, f.status)
            from Food f where f.id in :ids""")
    List<FoodDto> findSnapshots(Collection<Long> ids);

    default void saveChanges(Food food) {
        saveAndFlush(food);
    }
}
