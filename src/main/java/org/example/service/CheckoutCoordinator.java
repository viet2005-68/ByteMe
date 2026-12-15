package org.example.service;

import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.example.common.ServiceBusyException;
import org.example.dto.CreateOrderRequest;
import org.example.dto.OrderDto;
import org.example.service.OrderService.CheckoutCommand;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashSet;
import java.util.HashMap;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.LongAdder;

/**
 * Pha 2 (ADR-07): đặt đơn theo lô (micro-batching, tương tự group commit).
 *
 * <p>Vấn đề: mỗi lần đặt đơn giữ khóa X trên hàng món tới lúc COMMIT, nên các đơn có chung món phải
 * chạy tuần tự và mỗi đơn trả trọn một lần COMMIT (fsync). Trong lúc chờ khóa, mỗi request còn giữ
 * một kết nối DB, nên một đợt đặt đơn làm cạn pool và các thao tác khác (nhân viên xử lý đơn, xem
 * lịch sử) cũng nhận 503.
 *
 * <p>Cách làm: request đặt đơn được xếp vào một hàng đợi có giới hạn trong bộ nhớ. Một số ít luồng
 * xử lý lấy tất cả request đang chờ (tối đa {@code maxBatch}, mỗi khách một đơn) và đặt chúng trong
 * MỘT transaction ({@link OrderService#createBatch}): mỗi món bị khóa và trừ kho một lần cho cả lô,
 * một lần COMMIT cho cả lô. Lô tự lớn lên theo tải: khi ít request, lô chỉ có một đơn và đi đúng
 * đường {@link OrderService#create} như trước.
 *
 * <p>Ngữ nghĩa không đổi: lô thất bại vì bất kỳ lý do gì sẽ rollback toàn bộ, rồi từng đơn được đặt
 * lại riêng bằng {@link OrderService#create}, nên mỗi khách nhận đúng kết quả/lỗi như khi không gộp.
 * Request chỉ bị từ chối (503) khi hàng đợi đầy hoặc chờ trong hàng quá {@code maxQueueWait}; một khi
 * đã được lấy vào lô thì luôn chờ tới khi có kết quả, nên không có chuyện client nhận 503 mà đơn vẫn được tạo.
 */
@Slf4j
@Service
public class CheckoutCoordinator {

    private static final class Pending {
        private static final int QUEUED = 0, TAKEN = 1, ABANDONED = 2;
        final CheckoutCommand command;
        final String key;
        final CompletableFuture<OrderDto> result = new CompletableFuture<>();
        final AtomicInteger state = new AtomicInteger(QUEUED);

        Pending(CheckoutCommand command, String key) {
            this.command = command;
            this.key = key;
        }

        boolean take() { return state.compareAndSet(QUEUED, TAKEN); }
        boolean abandon() { return state.compareAndSet(QUEUED, ABANDONED); }
    }

    private final OrderService orders;
    private final IdempotentCheckoutService keyed;
    private final boolean enabled;
    private final int workers;
    private final int maxBatch;
    private final long maxQueueWaitNanos;
    private final BlockingQueue<Pending> queue;
    private final List<Thread> threads = new ArrayList<>();
    private volatile boolean running;

    private final LongAdder batches = new LongAdder();
    private final LongAdder batchedOrders = new LongAdder();
    private final LongAdder fallbacks = new LongAdder();
    private final LongAdder rejected = new LongAdder();

    public CheckoutCoordinator(OrderService orders, IdempotentCheckoutService keyed,
            @Value("${byteme.orders.batching.enabled:true}") boolean enabled,
            @Value("${byteme.orders.batching.workers:4}") int workers,
            @Value("${byteme.orders.batching.max-batch:32}") int maxBatch,
            @Value("${byteme.orders.batching.max-queue:2000}") int maxQueue,
            @Value("${byteme.orders.batching.max-queue-wait:5s}") Duration maxQueueWait) {
        if (workers < 1 || maxBatch < 1 || maxQueue < 1 || maxQueueWait.isNegative())
            throw new IllegalArgumentException("Cấu hình đặt đơn theo lô không hợp lệ");
        this.orders = orders;
        this.keyed = keyed;
        this.enabled = enabled;
        this.workers = workers;
        this.maxBatch = maxBatch;
        this.maxQueueWaitNanos = maxQueueWait.toNanos();
        this.queue = new ArrayBlockingQueue<>(maxQueue);
    }

    @PostConstruct
    void start() {
        if (!enabled) return;
        running = true;
        for (int i = 0; i < workers; i++) {
            Thread t = Thread.ofPlatform().daemon().name("checkout-batch-" + i).start(this::workLoop);
            threads.add(t);
        }
    }

    @PreDestroy
    void stop() {
        running = false;
        threads.forEach(Thread::interrupt);
        for (Thread t : threads) {
            try { t.join(5_000); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        }
        Pending p;
        while ((p = queue.poll()) != null) {
            if (p.abandon()) p.result.completeExceptionally(busy());
        }
    }

    /** Đặt đơn cho khách; chặn tới khi có kết quả. Ném lại đúng lỗi nghiệp vụ như {@link OrderService#create}. */
    public OrderDto submit(long customerId, CreateOrderRequest request) {
        if (!enabled) return orders.create(customerId, request);
        // Lỗi dữ liệu đầu vào trả ngay, không chiếm chỗ trong hàng đợi.
        return enqueue(new Pending(new CheckoutCommand(customerId, orders.validate(request)), null));
    }

    public OrderDto submitKeyed(long customerId, String key, CreateOrderRequest request) {
        if (!enabled) return keyed.create(customerId, key, request);
        IdempotentCheckoutService.validateKey(key);
        return enqueue(new Pending(new CheckoutCommand(customerId, orders.validate(request)), key));
    }

    private OrderDto enqueue(Pending pending) {
        if (!queue.offer(pending)) {
            rejected.increment();
            throw busy();
        }
        try {
            try {
                return pending.result.get(maxQueueWaitNanos, TimeUnit.NANOSECONDS);
            } catch (TimeoutException stillWaiting) {
                if (pending.abandon()) {
                    rejected.increment();
                    throw busy();
                }
                // Đã nằm trong một lô đang chạy: chờ kết quả thật (lô bị chặn bởi timeout transaction).
                return pending.result.get();
            }
        } catch (ExecutionException e) {
            if (e.getCause() instanceof RuntimeException runtime) throw runtime;
            if (e.getCause() instanceof Error error) throw error;
            throw new IllegalStateException(e.getCause());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            if (pending.abandon()) throw busy();
            throw new IllegalStateException("Bị ngắt khi đang chờ kết quả đặt đơn", e);
        }
    }

    private void workLoop() {
        Deque<Pending> carry = new ArrayDeque<>();
        while (running) {
            try {
                List<Pending> batch = nextBatch(carry);
                if (!batch.isEmpty()) process(batch);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            } catch (RuntimeException e) {
                log.error("Lỗi không mong đợi trong luồng đặt đơn theo lô", e);
            }
        }
    }

    /** Lấy request đầu tiên (chờ nếu cần) rồi gom thêm mọi request đang có sẵn, mỗi khách một đơn. */
    private List<Pending> nextBatch(Deque<Pending> carry) throws InterruptedException {
        List<Pending> batch = new ArrayList<>();
        Set<Long> customers = new HashSet<>();
        // Đơn thứ hai của cùng một khách đã được lấy ở vòng trước: xử lý trước tiên ở vòng này.
        int carried = carry.size();
        for (int i = 0; i < carried && batch.size() < maxBatch; i++) {
            Pending p = carry.pollFirst();
            if (customers.add(p.command.customerId())) batch.add(p); else carry.addLast(p);
        }
        if (batch.isEmpty()) {
            Pending first = queue.poll(200, TimeUnit.MILLISECONDS);
            if (first == null || !first.take()) return batch;
            customers.add(first.command.customerId());
            batch.add(first);
        }
        while (batch.size() < maxBatch) {
            Pending p = queue.poll();
            if (p == null) break;
            if (!p.take()) continue;   // client đã bỏ cuộc trong lúc chờ
            if (customers.add(p.command.customerId())) batch.add(p); else carry.addLast(p);
        }
        return batch;
    }

    private void process(List<Pending> batch) {
        if (batch.size() == 1) {
            runSingle(batch.get(0));
            return;
        }
        List<OrderDto> results;
        try {
            var keys = new HashMap<Long,String>();
            for (var p : batch) if (p.key != null) keys.put(p.command.customerId(), p.key);
            var commands = batch.stream().map(p -> p.command).toList();
            results = keys.isEmpty() ? orders.createBatch(commands) : keyed.createBatch(commands, keys);
        } catch (RuntimeException batchFailed) {
            // Có đơn không đặt được (giỏ rỗng, thiếu kho...): đặt lại từng đơn để mỗi khách nhận đúng kết quả.
            fallbacks.increment();
            batch.forEach(this::runSingle);
            return;
        }
        batches.increment();
        batchedOrders.add(batch.size());
        for (int i = 0; i < batch.size(); i++) batch.get(i).result.complete(results.get(i));
    }

    private void runSingle(Pending p) {
        try {
            p.result.complete(p.key == null
                    ? orders.create(p.command.customerId(), p.command.input())
                    : keyed.create(p.command.customerId(), p.key, p.command.input()));
        } catch (RuntimeException | Error e) {
            p.result.completeExceptionally(e);
        }
    }

    private static ServiceBusyException busy() {
        return new ServiceBusyException("CHECKOUT_BUSY", "Hệ thống đang nhận quá nhiều đơn, vui lòng thử lại sau.");
    }

    // Số đo cho Prometheus (đăng ký ở tầng platform).
    public boolean enabled() { return enabled; }
    public int queued() { return queue.size(); }
    public long batchCount() { return batches.sum(); }
    public long batchedOrderCount() { return batchedOrders.sum(); }
    public long fallbackCount() { return fallbacks.sum(); }
    public long rejectedCount() { return rejected.sum(); }
}
