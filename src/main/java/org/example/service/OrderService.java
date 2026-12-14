package org.example.service;

import lombok.RequiredArgsConstructor;
import org.example.common.BusinessException;
import org.example.dto.FoodDto;
import org.example.dto.CreateOrderRequest;
import org.example.dto.OrderDto;
import org.example.dto.OrderItemDto;
import org.example.dto.OrderPage;
import org.example.dto.OrderSummaryPage;
import org.example.repository.CheckoutItemsRepository;
import org.example.repository.EmployeeOrderSummaryRepository;
import org.example.dto.OrderReadHeader;
import org.example.dto.OrderReadItem;
import org.example.entity.*;
import org.example.repository.OrderReadRepository;
import org.example.repository.OrderRepository;
import org.example.repository.OrderItemWriteRepository;
import org.example.shared.api.Role;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class OrderService {
    // Default queue excludes finished orders.
    private static final List<OrderStatus> EMPLOYEE_QUEUE =
            List.of(OrderStatus.PENDING, OrderStatus.CONFIRMED, OrderStatus.PROCESSING, OrderStatus.SHIPPING);

    private static final String EMPLOYEE_QUEUE_JSON = EMPLOYEE_QUEUE.stream()
            .map(OrderStatus::name)
            .collect(Collectors.joining("\",\"", "[\"", "\"]"));

    private final OrderRepository orders;
    private final OrderItemWriteRepository orderItemWrites;
    private final OrderReadRepository orderReads;
    private final EmployeeOrderSummaryRepository employeeSummaries;
    private final CartService cartService;
    private final FoodService foodService;
    private final OrderEventPublisher orderEvents;
    private final Clock clock;
    private final CheckoutItemsRepository checkoutItems;

    @Value("${byteme.orders.cqrs-enabled:false}")
    private boolean cqrsEnabled;

    /** Kiểm tra và chuẩn hóa yêu cầu đặt đơn theo loại đơn (không chạm DB). */
    public CreateOrderRequest validate(CreateOrderRequest request) {
        return applyOrderTypeRules(request);
    }

    /** Một yêu cầu đặt đơn đã qua {@link #validate}, dùng cho đặt đơn theo lô. */
    public record CheckoutCommand(long customerId, CreateOrderRequest input) {}

    /**
     * Pha 2 (ADR-07): đặt nhiều đơn của NHIỀU KHÁCH KHÁC NHAU trong MỘT transaction.
     * Mỗi món chỉ bị trừ kho MỘT lần cho cả lô (tổng số lượng), nên khóa hàng món và lần COMMIT
     * được chia cho mọi đơn trong lô thay vì mỗi đơn giữ khóa riêng.
     * Bất kỳ lỗi nào (giỏ rỗng, thiếu kho, món ngừng bán...) đều làm rollback cả lô; bên gọi
     * (CheckoutCoordinator) khi đó xử lý lại từng đơn bằng {@link #create} để mỗi khách nhận đúng lỗi của mình.
     */
    @Transactional
    public List<OrderDto> createBatch(List<CheckoutCommand> commands) {
        if (commands.stream().map(CheckoutCommand::customerId).distinct().count() != commands.size()) {
            throw new IllegalArgumentException("Một lô không được có hai đơn của cùng một khách");
        }
        // 1) Khóa giỏ theo mã khách tăng dần (thứ tự khóa cố định giữa các lô) và đọc món.
        Map<Long, Map<Long, Integer>> carts = new HashMap<>();
        commands.stream().map(CheckoutCommand::customerId).sorted().forEach(customerId -> {
            Map<Long, Integer> cart = cartService.getItemsForCheckout(customerId);
            if (cart.isEmpty()) throw BusinessException.invalid("EMPTY_CART", "Giỏ hàng đang rỗng.");
            carts.put(customerId, cart);
        });
        // 2) Phần không tranh chấp: header đơn và dọn giỏ của từng khách.
        List<Order> saved = new ArrayList<>(commands.size());
        Map<Long, Integer> total = new HashMap<>();
        for (CheckoutCommand command : commands) {
            saved.add(orders.save(newOrder(command.customerId(), command.input())));
            cartService.clearCart(command.customerId());
            carts.get(command.customerId()).forEach((foodId, quantity) -> total.merge(foodId, quantity, Integer::sum));
        }
        // 3) Vùng tranh chấp: trừ kho MỘT lần mỗi món cho tổng của cả lô, theo mã món tăng dần.
        Map<Long, FoodDto> reserved = foodService.reserveStock(total);
        List<OrderDto> result = new ArrayList<>(commands.size());
        for (int i = 0; i < commands.size(); i++) {
            Order order = saved.get(i);
            result.add(writeItems(order, carts.get(commands.get(i).customerId()), reserved));
        }
        return result;
    }

    // Only for a single RabbitMQ delivery, after checking the cart under its write lock.
    // The caller owns the transaction and needs only the ID for the status endpoint.
    @Transactional(propagation = Propagation.MANDATORY)
    long createFromLockedCart(long customerId, CreateOrderRequest request, List<CartService.CheckoutLine> cart) {
        if (cart.isEmpty()) throw BusinessException.invalid("EMPTY_CART", "Giỏ hàng đang rỗng.");
        Map<Long, Integer> quantities = new LinkedHashMap<>();
        for (var line : cart) quantities.merge(line.foodId(), line.quantity(), Math::addExact);
        Order saved = orders.save(newOrder(customerId, applyOrderTypeRules(request)));
        cartService.clearCart(customerId);

        var ids = quantities.keySet().stream().sorted().toList();
        var locked = checkoutItems.lockStock(ids);
        for (long id : ids) {
            var stock = locked.get(id);
            if (stock == null) throw FoodService.foodNotFound();
            FoodService.requireAvailable(stock.name(), stock.status(), stock.available(), quantities.get(id));
        }
        checkoutItems.insertAndDeduct(saved.getId(), quantities, locked);
        return saved.getId();
    }

    // Checkout runs atomically.
    @Transactional
    public OrderDto create(long customerId, CreateOrderRequest request) {
        CreateOrderRequest input = applyOrderTypeRules(request);
        Map<Long, Integer> cart = cartService.getItemsForCheckout(customerId);
        if (cart.isEmpty()) throw BusinessException.invalid("EMPTY_CART", "Giỏ hàng đang rỗng.");

        // Pha 2 (ADR-05): chèn header và dọn giỏ trước để rút ngắn thời gian giữ khóa món.
        Order saved = orders.save(newOrder(customerId, input));
        cartService.clearCart(customerId);
        // Trừ kho theo mã món tăng dần, rồi thêm dòng đơn theo thứ tự giỏ hàng.
        // Lỗi kho sẽ rollback cả header và thao tác dọn giỏ.
        Map<Long, FoodDto> reserved = foodService.reserveStock(cart);
        return writeItems(saved, cart, reserved);
    }

    private OrderDto writeItems(Order saved, Map<Long, Integer> cart, Map<Long, FoodDto> reserved) {
        // For small carts, the original JPA path avoids the reload queries required by JDBC.
        if (cart.size() < 4) {
            cart.forEach((foodId, quantity) -> {
                FoodDto food = reserved.get(foodId);
                addItem(saved, food, food.price(), quantity);
            });
            return OrderDto.fromEntity(saved);
        }
        List<OrderItem> items = cart.entrySet().stream().map(entry -> {
            FoodDto food = reserved.get(entry.getKey());
            return OrderItem.builder().order(saved).foodId(food.id()).foodName(food.name())
                    .unitPrice(food.price()).quantity(entry.getValue()).build();
        }).toList();
        Order reloaded = orderItemWrites.insertAndReload(saved, items);
        return OrderDto.fromEntity(reloaded);
    }

    @Transactional
    public Optional<Long> createFlashSaleOrder(long customerId, CreateOrderRequest input, long foodId, BigDecimal salePrice) {
        return foodService.reserveFlashSalePortion(foodId).map(food -> {
            Order order = newOrder(customerId, input);
            addItem(order, food, salePrice, 1);
            return orders.save(order).getId();
        });
    }

    private Order newOrder(long customerId, CreateOrderRequest input) {
        Instant now = now();
        return Order.builder()
                .userId(customerId)
                .orderType(input.orderType())
                .status(OrderStatus.PENDING)
                .tableNumber(input.tableNumber())
                .recipientName(input.recipientName())
                .shippingPhone(input.shippingPhone())
                .shippingAddress(input.shippingAddress())
                .paymentMethod(input.paymentMethod())
                .note(input.note())
                .createdAt(now)
                .updatedAt(now)
                .build();
    }

    private static void addItem(Order order, FoodDto food, BigDecimal price, int quantity) {
        order.getItems().add(OrderItem.builder()
                .order(order)
                .foodId(food.id())
                .foodName(food.name())
                .unitPrice(price)
                .quantity(quantity)
                .build());
    }

    @Transactional(readOnly = true)
    public OrderSummaryPage listEmployeeSummaries(OrderStatus status, OrderType type, int page, int size) {
        validatePage(page, size);
        var statuses = status == null ? EMPLOYEE_QUEUE : List.of(status);
        return employeeSummaries.findPage(statuses.stream().map(OrderStatus::name).toList(), type, page, size);
    }

    @Transactional(readOnly = true)
    public OrderPage list(long userId, Role role, OrderStatus status, OrderType type, int page, int size) {
        validatePage(page, size);
        List<OrderStatus> statuses;
        if (status != null) statuses = List.of(status);
        else if (role == Role.EMPLOYEE) statuses = EMPLOYEE_QUEUE;
        else statuses = List.of(OrderStatus.values());
        // Customers only see their own orders.
        Long ownerId = role == Role.CUSTOMER ? userId : null;

        List<OrderDto> content = cqrsEnabled
                ? readProjections(ownerId, statuses, type, page, size)
                : orders.findPage(ownerId, statuses, type, page, size).stream().map(OrderDto::fromEntity).toList();
        long total;
        if (role == Role.EMPLOYEE && status == null) {
            total = orders.countEmployeeQueue(EMPLOYEE_QUEUE_JSON, type == null ? null : type.name());
        } else if (role == Role.EMPLOYEE) {
            total = type == null ? orders.countByStatus(status) : orders.countByStatusAndOrderType(status, type);
        } else {
            total = orders.countMatching(ownerId, statuses, type);
        }
        return new OrderPage(content, page, size, total);
    }

    private static void validatePage(int page, int size) {
        if (page < 0 || size < 1 || size > 100 || page > Integer.MAX_VALUE / size) {
            throw BusinessException.invalid("VALIDATION_ERROR", "page >= 0; size từ 1 đến 100.");
        }
    }

    private List<OrderDto> readProjections(Long ownerId, List<OrderStatus> statuses, OrderType type, int page, int size) {
        List<OrderReadHeader> headers = orderReads.findHeaders(ownerId, statuses, type, page, size);
        if (headers.isEmpty()) return List.of();

        var orderIds = headers.stream().map(OrderReadHeader::id).toList();
        Map<Long, List<OrderItemDto>> items = orderReads.findItems(orderIds).stream()
                .collect(Collectors.groupingBy(OrderReadItem::orderId,
                        Collectors.mapping(OrderReadItem::toDto, Collectors.toUnmodifiableList())));
        return headers.stream()
                .map(header -> header.toDto(items.getOrDefault(header.id(), List.of())))
                .toList();
    }

    @Transactional(readOnly = true)
    public OrderDto get(long userId, Role role, long orderId) {
        Order order = orders.findById(orderId).orElseThrow(OrderService::orderNotFound);
        if (role == Role.CUSTOMER) requireOwner(order, userId);
        return OrderDto.fromEntity(order);
    }

    @Transactional
    public OrderDto cancel(long customerId, long orderId) {
        Order order = orders.findByIdForUpdate(orderId).orElseThrow(OrderService::orderNotFound);
        requireOwner(order, customerId);
        // Customers can cancel pending orders only.
        if (order.getStatus() != OrderStatus.PENDING) throw invalidTransition();
        return OrderDto.fromEntity(moveTo(order, OrderStatus.CANCELLED, customerId));
    }

    @Transactional
    public OrderDto confirm(long employeeId, long orderId) {
        return updateStatus(employeeId, orderId, OrderStatus.CONFIRMED);
    }

    @Transactional
    public OrderDto updateStatus(long employeeId, long orderId, OrderStatus next) {
        if (next == OrderStatus.PENDING)
            throw BusinessException.invalid("VALIDATION_ERROR", "Không thể chuyển đơn về PENDING.");
        Order order = orders.findByIdForUpdate(orderId).orElseThrow(OrderService::orderNotFound);
        if (!canMove(order, next)) throw invalidTransition();
        return OrderDto.fromEntity(moveTo(order, next, employeeId));
    }

    // Allowed transitions depend on order type.
    private static boolean canMove(Order order, OrderStatus next) {
        return switch (order.getStatus()) {
            case PENDING -> next == OrderStatus.CONFIRMED || next == OrderStatus.CANCELLED;
            case CONFIRMED -> next == OrderStatus.PROCESSING || next == OrderStatus.CANCELLED;
            case PROCESSING -> next == OrderStatus.CANCELLED
                    || (order.getOrderType() == OrderType.DINE_IN && next == OrderStatus.COMPLETED)
                    || (order.getOrderType() == OrderType.DELIVERY && next == OrderStatus.SHIPPING);
            case SHIPPING -> next == OrderStatus.COMPLETED;
            case COMPLETED, CANCELLED -> false;
        };
    }

    // Trạng thái đơn được phép chuyển sang CANCELLED (khách và nhân viên).
    private static final Set<OrderStatus> CANCELLABLE_STATUSES =
            Set.of(OrderStatus.PENDING, OrderStatus.CONFIRMED, OrderStatus.PROCESSING);

    private Order moveTo(Order order, OrderStatus next, long actorId) {
        Instant now = now();
        if (next == OrderStatus.CANCELLED) {
            if (!canMove(order, OrderStatus.CANCELLED)) throw invalidTransition();
            // Chuyển trạng thái có điều kiện: chỉ hoàn kho khi đúng một dòng đơn bị đổi.
            // Hai yêu cầu hủy cùng một đơn đồng thời chỉ một yêu cầu được phép khóa và đổi,
            // yêu cầu kia nhận 409 INVALID_ORDER_TRANSITION -> không hoàn kho hai lần.
            int updated = orders.cancelIf(order.getId(), OrderStatus.CANCELLED, now, now, CANCELLABLE_STATUSES);
            if (updated == 0) throw invalidTransition();
            // Đọc lại đơn trong cùng transaction (khóa đơn đã được giữ bởi cancelIf ở trên).
            order = orders.findById(order.getId()).orElseThrow(OrderService::orderNotFound);
            // Hoàn kho theo mã món tăng dần: cùng thứ tự khóa với checkout, hai lần hủy chạm cùng món không deadlock.
            order.getItems().stream()
                    .sorted(Comparator.comparing(OrderItem::getFoodId))
                    .forEach(item -> foodService.releaseStock(item.getFoodId(), item.getQuantity()));
            order.setCancelledAt(now);
        }
        if (next == OrderStatus.CONFIRMED) {
            // Record who confirmed and when.
            order.setConfirmedBy(actorId);
            order.setConfirmedAt(now);
        }
        if (next == OrderStatus.COMPLETED) order.setCompletedAt(now);
        // JPA persists changes at commit.
        order.setStatus(next);
        order.setUpdatedAt(now);
        orderEvents.recordStatusChange(order.getUserId(), order.getId(), next, now);
        return order;
    }

    // Validate fields for each order type.
    static CreateOrderRequest applyOrderTypeRules(CreateOrderRequest input) {
        String note = trimToNull(input.note());
        if (input.orderType() == OrderType.DINE_IN) {
            if (input.recipientName() != null || input.shippingPhone() != null || input.shippingAddress() != null
                    || input.paymentMethod() == PaymentMethod.COD)
                throw BusinessException.invalid("VALIDATION_ERROR", "DINE_IN không nhận thông tin giao hàng hoặc thanh toán COD.");
            return new CreateOrderRequest(input.orderType(), required(input.tableNumber(), "tableNumber"),
                    null, null, null, input.paymentMethod(), note);
        }
        if (input.tableNumber() != null || input.paymentMethod() == PaymentMethod.CASH)
            throw BusinessException.invalid("VALIDATION_ERROR", "DELIVERY không nhận tableNumber hoặc thanh toán CASH.");
        return new CreateOrderRequest(input.orderType(), null, required(input.recipientName(), "recipientName"),
                required(input.shippingPhone(), "shippingPhone"),
                required(input.shippingAddress(), "shippingAddress"), input.paymentMethod(), note);
    }

    private static String required(String value, String field) {
        String result = trimToNull(value);
        if (result == null) throw BusinessException.invalid("VALIDATION_ERROR", field + " là bắt buộc với loại đơn này.");
        return result;
    }

    // Treat blank text as missing.
    private static String trimToNull(String value) {
        String result = value == null ? null : value.trim();
        return result == null || result.isEmpty() ? null : result;
    }

    private static void requireOwner(Order order, long customerId) {
        if (!order.getUserId().equals(customerId))
            throw BusinessException.forbidden("FORBIDDEN", "Đơn hàng không thuộc khách hàng hiện tại.");
    }

    private Instant now() {
        return clock.instant().truncatedTo(ChronoUnit.MICROS);
    }

    private static BusinessException orderNotFound() {
        return BusinessException.notFound("ORDER_NOT_FOUND", "Không tìm thấy đơn hàng.");
    }

    private static BusinessException invalidTransition() {
        return BusinessException.conflict("INVALID_ORDER_TRANSITION", "Không thể chuyển trạng thái đơn hàng.");
    }
}
