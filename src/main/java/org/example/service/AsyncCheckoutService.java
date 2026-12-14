package org.example.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.example.common.BusinessException;
import org.example.common.ServiceBusyException;
import org.example.dto.CheckoutKey;
import org.example.dto.CreateOrderRequest;
import org.example.repository.CheckoutRequestRepository;
import org.example.repository.CheckoutRequestRepository.Request;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.time.Duration;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

@Service
@ConditionalOnProperty(name = "byteme.orders.rabbit-checkout.enabled", havingValue = "true")
public class AsyncCheckoutService {
    private static final TypeReference<List<CartService.CheckoutLine>> CART_TYPE = new TypeReference<>() {};

    private final CheckoutRequestRepository requests;
    private final ObjectMapper json;
    private final CartService carts;
    private final OrderService orders;

    private final TransactionTemplate transactions;
    private final Semaphore admission;
    private final Duration admissionWait;

    public AsyncCheckoutService(CheckoutRequestRepository requests, ObjectMapper json, CartService carts, OrderService orders,
                                PlatformTransactionManager manager,
                                @Value("${byteme.orders.rabbit-checkout.admission-concurrency:16}") int limit,
                                @Value("${byteme.orders.rabbit-checkout.admission-wait:5s}") Duration wait) {
        if (limit < 1 || wait.isNegative()) throw new IllegalArgumentException("Invalid checkout admission limits");
        this.requests = requests;
        this.json = json;
        this.carts = carts;
        this.orders = orders;
        this.transactions = new TransactionTemplate(manager);
        this.admission = new Semaphore(limit, true);
        this.admissionWait = wait;
    }

    public record Result(UUID requestId, String status, Long orderId, String errorCode) {}

    public Result accept(long customerId, UUID requestId, CreateOrderRequest input) {
        CheckoutKey key = new CheckoutKey(customerId, requestId);
        CreateOrderRequest command = orders.validate(input);
        // Wait before starting the transaction, so requests waiting here hold no JDBC connection.
        try {
            if (!admission.tryAcquire(admissionWait.toNanos(), TimeUnit.NANOSECONDS)) throw admissionBusy();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw admissionBusy();
        }
        try {
            return transactions.execute(status -> enqueueFromCart(key, command));
        } finally {
            admission.release();
        }
    }

    private static ServiceBusyException admissionBusy() {
        return new ServiceBusyException("CHECKOUT_BUSY", "Hệ thống đang nhận quá nhiều đơn, vui lòng thử lại sau.");
    }

    private Result enqueueFromCart(CheckoutKey key, CreateOrderRequest command) {
        // Snapshot the committed cart and persist the request in one round trip.
        try {
            int inserted = requests.enqueueFromCart(key, write(command));
            if (inserted == 1) return new Result(key.requestId(), "QUEUED", null, null);
        } catch (DuplicateKeyException duplicate) {
            return replay(key, requests.find(key, false), command);
        }
        Request previous = requests.find(key, false);
        if (previous != null) return replay(key, previous, command);
        throw BusinessException.invalid("EMPTY_CART", "Giỏ hàng đang rỗng.");
    }

    private static Result result(CheckoutKey key, Request request) {
        return new Result(key.requestId(), request.status(), request.orderId(), request.errorCode());
    }

    private Result replay(CheckoutKey key, Request previous, CreateOrderRequest command) {
        if (!command.equals(readCommand(previous.command()))) {
            throw BusinessException.conflict("CHECKOUT_KEY_REUSED", "Mã yêu cầu đã được dùng cho dữ liệu khác.");
        }
        return result(key, previous);
    }

    public Result status(CheckoutKey key) {
        Request request = requests.find(key, false);
        if (request == null) throw BusinessException.notFound("CHECKOUT_NOT_FOUND", "Không tìm thấy yêu cầu đặt đơn.");
        return result(key, request);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public List<CheckoutKey> unpublished() {
        return requests.unpublished();
    }

    @Transactional
    public void published(List<CheckoutKey> confirmed) {
        requests.published(confirmed);
    }

    @Transactional
    public int processBatch(List<CheckoutKey> batch) {
        // Use the same lock order for concurrent deliveries and broker redeliveries.
        List<CheckoutKey> ordered = batch.stream().sorted(Comparator.comparingLong(CheckoutKey::customerId)).toList();
        List<CheckoutKey> accepted = new ArrayList<>();
        List<OrderService.CheckoutCommand> commands = new ArrayList<>();
        for (CheckoutKey key : ordered) {
            Request request = requests.find(key, true);
            if (request == null || !request.status().equals("QUEUED")) continue;
            var snapshot = carts.snapshotForCheckout(key.customerId());
            if (!readCart(request.cart()).equals(snapshot)) {
                fail(key, "CART_CHANGED");
                continue;
            }
            if (ordered.size() == 1) {
                long orderId = orders.createFromLockedCart(key.customerId(), readCommand(request.command()), snapshot);
                requests.created(key, orderId);
                return 1;
            }
            accepted.add(key);
            commands.add(new OrderService.CheckoutCommand(key.customerId(), readCommand(request.command())));
        }

        if (commands.isEmpty()) return 0;
        var created = commands.size() == 1
                ? List.of(orders.create(commands.getFirst().customerId(), commands.getFirst().input()))
                : orders.createBatch(commands);
        for (int i = 0; i < accepted.size(); i++) {
            requests.created(accepted.get(i), created.get(i).id());
        }
        return created.size();
    }

    @Transactional
    public void fail(CheckoutKey key, String code) {
        requests.fail(key, code);
    }

    private String write(Object value) {
        try {
            return json.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Cannot encode checkout request", e);
        }
    }

    private CreateOrderRequest readCommand(String value) {
        try {
            return json.readValue(value, CreateOrderRequest.class);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Cannot decode checkout request", e);
        }
    }

    private List<CartService.CheckoutLine> readCart(String value) {
        try {
            return json.readValue(value, CART_TYPE).stream()
                    .sorted(Comparator.comparingLong(CartService.CheckoutLine::lineId)).toList();
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Cannot decode checkout cart", e);
        }
    }
}
