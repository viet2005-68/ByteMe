package org.example.repository;

import jakarta.persistence.LockModeType;
import org.example.dto.CartReadRow;
import org.example.entity.Cart;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

import java.util.List;
import java.util.Optional;

public interface CartRepository extends JpaRepository<Cart, Long> {
    // Lock hàng giỏ (SELECT ... FOR UPDATE) để thêm món và checkout cùng người dùng được tuần tự hóa:
    // món thêm vào không bị mất giữa hai tác thao tác đồng thời.
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select c from Cart c where c.userId = :userId")
    Optional<Cart> findByUserIdForUpdate(Long userId);

    @Query("""
            select new org.example.dto.CartReadRow(c.id, i.id, i.quantity,
                new org.example.dto.FoodDto(f.id, f.categoryId, f.name, f.description,
                    f.price, f.imageUrl, f.stockQuantity, f.status))
            from Cart c left join c.items i left join Food f on f.id = i.foodId
            where c.userId = :userId
            order by i.id
            """)
    List<CartReadRow> readCart(Long userId);

    // Pha 2 (ADR-05): dọn giỏ sau checkout bằng một câu DELETE thay vì nạp giỏ rồi xóa từng dòng.
    @Modifying
    @Query("delete from CartItem i where i.cart.id in (select c.id from Cart c where c.userId = :userId)")
    int deleteItemsOfUser(Long userId);

    default void saveChanges(Cart cart) {
        saveAndFlush(cart);
    }
}
