package org.example.service;

import lombok.RequiredArgsConstructor;
import org.example.dto.AddToCartRequest;
import org.example.dto.CartDto;
import org.example.dto.CartItemDto;
import org.example.dto.UpdateCartItemRequest;
import org.example.entity.Cart;
import org.example.entity.CartItem;
import org.example.repository.CartRepository;
import org.example.common.BusinessException;
import org.example.dto.FoodDto;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

@Service
@RequiredArgsConstructor
public class CartService {

    private final CartRepository cartRepository;
    private final FoodService foodService;

    @Transactional(readOnly = true)
    public CartDto getCart(long userId) {
        return cartRepository.findByUserId(userId)
                .map(this::toCartDto)
                .orElseGet(() -> new CartDto(null, userId, List.of()));
    }

    @Transactional
    public CartDto addToCart(long userId, AddToCartRequest request) {
        // Khóa hàng giỏ trước khi đọc/ghi: thêm đồng thời và checkout cùng giỏ được tuần tự hóa,
        // món thêm vào không bị mất giữa hai tác thao tác.
        Cart cart = cartRepository.findByUserIdForUpdate(userId)
                .orElseGet(() -> cartRepository.save(Cart.builder().userId(userId).build()));
        FoodDto food = foodService.getAvailableFood(request.foodId());

        Optional<CartItem> existingItem = cart.getItems().stream()
                .filter(item -> item.getFoodId().equals(food.id()))
                .findFirst();

        if (existingItem.isPresent()) {
            CartItem item = existingItem.get();
            try {
                item.setQuantity(Math.addExact(item.getQuantity(), request.quantity()));
            } catch (ArithmeticException error) {
                throw BusinessException.invalid("VALIDATION_ERROR", "Số lượng quá lớn.");
            }
        } else {
            CartItem newItem = CartItem.builder()
                    .cart(cart)
                    .foodId(food.id())
                    .quantity(request.quantity())
                    .build();
            cart.getItems().add(newItem);
        }

        cartRepository.saveChanges(cart);
        return toCartDto(cart);
    }

    @Transactional
    public CartDto updateCartItem(long userId, Long cartItemId, UpdateCartItemRequest request) {
        Cart cart = cartRepository.findByUserIdForUpdate(userId).orElseThrow(CartService::cartItemNotFound);

        CartItem cartItem = cart.getItems().stream()
                .filter(item -> item.getId().equals(cartItemId))
                .findFirst()
                .orElseThrow(CartService::cartItemNotFound);

        cartItem.setQuantity(request.quantity());
        cartRepository.saveChanges(cart);
        return toCartDto(cart);
    }

    @Transactional
    public CartDto removeCartItem(long userId, Long cartItemId) {
        Cart cart = cartRepository.findByUserIdForUpdate(userId).orElseThrow(CartService::cartItemNotFound);

        boolean removed = cart.getItems().removeIf(item -> item.getId().equals(cartItemId));
        if (!removed) {
            throw cartItemNotFound();
        }

        cartRepository.saveChanges(cart);
        return toCartDto(cart);
    }


    @Transactional
    public Map<Long, Integer> getItemsForCheckout(long userId) {
        // Khóa hàng giỏ khi checkout: khách không thể thêm/sửa giỏ bên enquanto đơn đang được tạo.
        Map<Long, Integer> items = new LinkedHashMap<>();
        cartRepository.findByUserIdForUpdate(userId).ifPresent(cart ->
                cart.getItems().forEach(item -> items.put(item.getFoodId(), item.getQuantity())));
        return items;
    }

    public record CheckoutLine(long lineId, long foodId, int quantity) {}

    @Transactional
    public List<CheckoutLine> snapshotForCheckout(long userId) {
        return cartRepository.findByUserIdForUpdate(userId)
                .map(cart -> cart.getItems().stream()
                        .map(item -> new CheckoutLine(item.getId(), item.getFoodId(), item.getQuantity()))
                        .toList())
                .orElseGet(List::of);
    }

    @Transactional
    public void clearCart(long userId) {
        // Một câu DELETE; hàng giỏ đã được khóa bởi getItemsForCheckout trong cùng transaction.
        cartRepository.deleteItemsOfUser(userId);
    }

    private CartDto toCartDto(Cart cart) {
        Map<Long, FoodDto> foods = foodService.findByIds(
                cart.getItems().stream().map(CartItem::getFoodId).toList());
        List<CartItemDto> items = cart.getItems().stream()
                .map(item -> new CartItemDto(item.getId(), foods.get(item.getFoodId()), item.getQuantity()))
                .toList();
        return new CartDto(cart.getId(), cart.getUserId(), items);
    }

    private static BusinessException cartItemNotFound() {
        return BusinessException.notFound("CART_ITEM_NOT_FOUND", "Không tìm thấy món trong giỏ hàng.");
    }
}
