package org.example;

import jakarta.persistence.EntityManagerFactory;
import org.hibernate.SessionFactory;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Objects;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.cache.CacheManager;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.cache.RedisCacheManager;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.util.AopTestUtils;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.support.TransactionTemplate;
import org.example.dto.AddToCartRequest;
import org.example.dto.FoodRequest;
import org.example.dto.OrderDto;
import org.example.dto.OrderHistoryEntry;
import org.example.dto.OrderPage;
import org.example.dto.OrderSummary;
import org.example.dto.UpdateCartItemRequest;
import org.example.service.CartService;
import org.example.service.FoodService;
import org.example.common.BusinessException;
import org.example.common.PageQuery;
import org.example.dto.CreateOrderRequest;
import org.example.entity.*;
import org.example.service.OrderService;
import org.example.repository.OrderItemWriteRepository;
import org.example.shared.api.Role;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import static org.example.OrderServiceTest.CUSTOMER;
import static org.example.OrderServiceTest.EMPLOYEE;
import static org.example.OrderServiceTest.assertCode;
import static org.example.OrderServiceTest.dineIn;
import static org.awaitility.Awaitility.await;
import static org.hamcrest.Matchers.contains;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Testcontainers
class OrderIntegrationTest {
    @Container static final MySQLContainer<?> MYSQL = new MySQLContainer<>("mysql:8.4")
            .withDatabaseName("order_integration").withInitScript("db/schema.sql");
    @Container static final GenericContainer<?> REDIS = new GenericContainer<>("redis:7.4-alpine")
            .withExposedPorts(6379);

    @DynamicPropertySource static void database(DynamicPropertyRegistry properties) {
        properties.add("spring.datasource.url", MYSQL::getJdbcUrl);
        properties.add("spring.datasource.username", MYSQL::getUsername);
        properties.add("spring.datasource.password", MYSQL::getPassword);
        properties.add("spring.cache.type", () -> "redis");
        properties.add("spring.data.redis.host", REDIS::getHost);
        properties.add("spring.data.redis.port", () -> REDIS.getMappedPort(6379));
        TestAuthKeys.register(properties);
    }

    @Autowired JdbcTemplate db;
    @Autowired MockMvc mvc;
    @Autowired OrderService service;
    @Autowired EntityManagerFactory entityManagerFactory;
    @Autowired FoodService foods;
    @Autowired CacheManager caches;
    @Autowired TransactionTemplate transactions;
    @MockitoSpyBean CartService carts;
    @MockitoSpyBean OrderItemWriteRepository itemWrites;

    @BeforeEach void seed() {
        caches.getCacheNames().forEach(name -> Objects.requireNonNull(caches.getCache(name)).invalidate());
        for (String table : List.of("checkout_idempotency", "order_items", "orders", "cart_items", "carts", "foods", "categories", "users"))
            db.update("DELETE FROM " + table);
        new ResourceDatabasePopulator(new ClassPathResource("db/seed.sql"))
                .execute(Objects.requireNonNull(db.getDataSource()));
    }

    private CartService cartTarget() {
        return AopTestUtils.getUltimateTargetObject(carts);
    }

    @Test void foodPaginationKeepsFilteredTotalsAndUsesDistinctRedisEntries() throws Exception {
        mvc.perform(get("/api/foods?categoryId=1"))
                .andExpect(status().isOk()).andExpect(header().doesNotExist("X-Total-Count"))
                .andExpect(jsonPath("$.length()").value(4));
        mvc.perform(get("/api/foods?categoryId=1&size=2"))
                .andExpect(status().isOk()).andExpect(header().string("X-Total-Count", "4"))
                .andExpect(jsonPath("$[*].id", contains(1, 2)));
        mvc.perform(get("/api/foods?categoryId=1&page=1&size=2"))
                .andExpect(status().isOk()).andExpect(header().string("X-Total-Count", "4"))
                .andExpect(jsonPath("$[*].id", contains(3, 9)));
        mvc.perform(get("/api/foods?categoryId=1&page=2&size=2"))
                .andExpect(status().isOk()).andExpect(header().string("X-Total-Count", "4"))
                .andExpect(jsonPath("$.length()").value(0));

        var pages = Objects.requireNonNull(caches.getCache("menuPages"));
        assertEquals(foods.getActiveFoods(1L, new PageQuery(0, 2)), pages.get("1:0:2").get());
        assertEquals(foods.getActiveFoods(1L, new PageQuery(1, 2)), pages.get("1:1:2").get());
        assertNull(pages.get("1:2:2"));

        mvc.perform(get("/api/foods/search").param("q", "Phở").param("categoryId", "1")
                        .param("page", "1").param("size", "1"))
                .andExpect(status().isOk()).andExpect(header().string("X-Total-Count", "2"))
                .andExpect(jsonPath("$[*].id", contains(2)));
        mvc.perform(get("/api/foods?page=1"))
                .andExpect(status().isOk()).andExpect(header().string("X-Total-Count", "17"))
                .andExpect(jsonPath("$.length()").value(0));
        mvc.perform(get("/api/foods?page=2147483647&size=2")).andExpect(status().isBadRequest());
        mvc.perform(get("/api/foods/search?q=Pho&size=0")).andExpect(status().isBadRequest());
    }

    @Test void committedMenuWritesInvalidateOnlyAffectedListsAndDetails() {
        var before = foods.getFoodById(1L);
        var oldCategory = foods.getActiveFoods(before.categoryId());
        long newCategory = before.categoryId() == 1L ? 2L : 1L;
        foods.getActiveFoods(newCategory);
        var unrelatedCategory = foods.getActiveFoods(3L);
        var all = foods.getActiveFoods(null);
        var page = new PageQuery(0, 1);
        var firstPage = foods.getActiveFoods(before.categoryId(), page);
        foods.getActiveFoods(before.categoryId(), new PageQuery(1, 2));
        foods.getActiveFoods(newCategory, page);
        foods.getActiveFoods(null, page);
        var unrelatedPage = foods.getActiveFoods(3L, page);
        assertInstanceOf(RedisCacheManager.class, caches);
        var lists = Objects.requireNonNull(caches.getCache("menuLists"));
        var pages = Objects.requireNonNull(caches.getCache("menuPages"));
        assertEquals(oldCategory, Objects.requireNonNull(lists.get(before.categoryId())).get());
        assertNotNull(lists.get(newCategory));
        assertNotNull(lists.get("all"));
        assertEquals(before, Objects.requireNonNull(caches.getCache("menuDetails").get(1L)).get());
        assertEquals(firstPage, Objects.requireNonNull(pages.get(before.categoryId() + ":0:1")).get());
        assertNotNull(pages.get(before.categoryId() + ":1:2"));
        assertNotNull(pages.get(newCategory + ":0:1"));
        assertNotNull(pages.get("all:0:1"));
        assertEquals(oldCategory, foods.getActiveFoods(before.categoryId()));
        assertEquals(before, foods.getFoodById(1L));

        var update = new FoodRequest(newCategory, "Món đổi danh mục", null, before.price(), null, null, null);
        foods.updateFood(1L, update);
        assertNull(caches.getCache("menuDetails").get(1L));
        assertNull(lists.get(before.categoryId()));
        assertNull(lists.get(newCategory));
        assertNull(lists.get("all"));
        assertNull(pages.get(before.categoryId() + ":0:1"));
        assertNull(pages.get(before.categoryId() + ":1:2"));
        assertNull(pages.get(newCategory + ":0:1"));
        assertNull(pages.get("all:0:1"));
        assertEquals(unrelatedCategory, Objects.requireNonNull(lists.get(3L)).get());
        assertEquals(unrelatedPage, Objects.requireNonNull(pages.get("3:0:1")).get());
        assertEquals(firstPage.totalElements() - 1, foods.getActiveFoods(before.categoryId(), page).totalElements());
        assertTrue(foods.getActiveFoods(before.categoryId()).stream().noneMatch(food -> food.id() == 1L));
        assertTrue(foods.getActiveFoods(newCategory).stream().anyMatch(food -> food.id() == 1L));
        assertEquals("Món đổi danh mục", foods.getFoodById(1L).name());

        var newCategoryPage = foods.getActiveFoods(newCategory, page);
        var created = foods.createFood(new FoodRequest(newCategory, "Món mới", null, before.price(), null, 1, null));
        assertEquals(all.size() + 1, foods.getActiveFoods(null).size());
        assertEquals(newCategoryPage.totalElements() + 1, foods.getActiveFoods(newCategory, page).totalElements());
        foods.getFoodById(created.id());
        foods.deleteFood(created.id());
        assertCode("FOOD_NOT_FOUND", () -> foods.getFoodById(created.id()));
        assertTrue(foods.getActiveFoods(newCategory).stream().noneMatch(food -> food.id().equals(created.id())));
        assertEquals(newCategoryPage.totalElements(), foods.getActiveFoods(newCategory, page).totalElements());
    }

    @Test void rolledBackMenuWriteDoesNotInvalidateCommittedCache() {
        var before = foods.getFoodById(1L);
        var page = foods.getActiveFoods(before.categoryId(), new PageQuery(0, 1));
        transactions.executeWithoutResult(tx -> {
            foods.updateFood(1L, new FoodRequest(before.categoryId(), "Món rollback", null,
                    before.price(), null, null, null));
            tx.setRollbackOnly();
        });
        assertEquals(before, Objects.requireNonNull(caches.getCache("menuDetails").get(1L)).get());
        var pages = Objects.requireNonNull(caches.getCache("menuPages"));
        assertEquals(page, Objects.requireNonNull(pages.get(before.categoryId() + ":0:1")).get());
        assertEquals(before, foods.getFoodById(1L));
    }

    @Test void checkoutUsesDatabaseStockAndMenuRefreshesWhenCacheExpires() {
        var before = foods.getFoodById(1L);
        var order = service.create(CUSTOMER, dineIn());
        int ordered = order.items().stream().filter(item -> item.foodId() == 1L).findFirst().orElseThrow().quantity();

        assertEquals(before.stockQuantity() - ordered, stock(1));
        await().atMost(Duration.ofSeconds(6)).untilAsserted(() ->
                assertEquals(before.stockQuantity() - ordered, foods.getFoodById(1L).stockQuantity()));
    }

    @Test void cqrsMatchesBatchFetchingAcrossFiltersAndKeepsQueriesBounded() {
        db.update("UPDATE orders SET created_at = '2026-10-01 03:01:00' WHERE id IN (1001, 1002)");
        var stats = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
        stats.setStatisticsEnabled(true);
        try {
            stats.clear();
            var batch = orderSamples();
            assertEquals(List.of(1002L, 1001L),
                    batch.getFirst().content().stream().limit(2).map(order -> order.id()).toList());
            assertTrue(batch.getLast().content().isEmpty());
            assertTrue(batch.getLast().totalElements() > 0);

            ReflectionTestUtils.setField(service, "cqrsEnabled", true);
            stats.clear();
            assertEquals(batch, orderSamples());
            long expectedQueries = batch.stream().mapToInt(page -> page.content().isEmpty() ? 2 : 3).sum();
            assertEquals(expectedQueries, stats.getPrepareStatementCount());
        } finally {
            ReflectionTestUtils.setField(service, "cqrsEnabled", false);
            stats.setStatisticsEnabled(false);
        }
    }

    @Test void historyUsesOneStatementAndKeepsCustomerScopeAndPageBoundaries() {
        db.update("UPDATE orders SET created_at = '2026-10-01 03:01:00' WHERE id IN (1001, 1002, 1004)");
        db.update("UPDATE foods SET price = 12345 WHERE id = 1");
        var stats = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
        stats.setStatisticsEnabled(true);
        try {
            stats.clear();
            var first = service.customerHistory(CUSTOMER, null, null, 0, 2);
            assertEquals(1, stats.getPrepareStatementCount());
            assertEquals(0, stats.getEntityLoadCount());
            assertEquals(0, stats.getCollectionLoadCount());
            assertTrue(first.hasNext());
            assertEquals(List.of(1004L, 1001L), first.content().stream().map(OrderHistoryEntry::id).toList());
            assertEquals(0, new BigDecimal("180000.00").compareTo(first.content().getLast().totalAmount()));
        } finally {
            stats.setStatisticsEnabled(false);
        }
        var last = service.customerHistory(CUSTOMER, null, null, 1, 2);
        assertFalse(last.hasNext());
        assertEquals(List.of(1007L), last.content().stream().map(OrderHistoryEntry::id).toList());
        var empty = service.customerHistory(CUSTOMER, null, null, 2, 2);
        assertTrue(empty.content().isEmpty());
        assertFalse(empty.hasNext());
        var filtered = service.customerHistory(CUSTOMER, OrderStatus.PENDING, OrderType.DELIVERY, 0, 1);
        assertFalse(filtered.hasNext());
        assertEquals(1001L, filtered.content().getFirst().id());
        assertTrue(service.customerHistory(CUSTOMER, null, OrderType.DINE_IN, 0, 2).content().isEmpty());
        assertCode("VALIDATION_ERROR", () -> service.customerHistory(CUSTOMER, null, null, -1, 10));
        assertCode("VALIDATION_ERROR", () -> service.customerHistory(CUSTOMER, null, null, 0, 101));
        assertCode("VALIDATION_ERROR", () -> service.customerHistory(CUSTOMER, null, null, Integer.MAX_VALUE, 2));
    }

    @Test void detailFetchesSnapshotInOneStatementAndPreservesAccessChecks() {
        var stats = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
        stats.setStatisticsEnabled(true);
        try {
            stats.clear();
            var order = service.get(CUSTOMER, Role.CUSTOMER, 1001);
            assertEquals(1, stats.getPrepareStatementCount());
            assertEquals(List.of(1L, 5L), order.items().stream().map(item -> item.foodId()).toList());
            assertEquals(0, new BigDecimal("180000.00").compareTo(order.totalAmount()));
            assertEquals(order, service.get(EMPLOYEE, Role.EMPLOYEE, 1001));
        } finally {
            stats.setStatisticsEnabled(false);
        }
        assertCode("FORBIDDEN", () -> service.get(5L, Role.CUSTOMER, 1001));
        assertCode("ORDER_NOT_FOUND", () -> service.get(CUSTOMER, Role.CUSTOMER, 9999));
    }

    @Test void queueSliceKeepsEmployeeFiltersAndSkipsCount() {
        var stats = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
        stats.setStatisticsEnabled(true);
        try {
            stats.clear();
            var queue = service.employeeQueue(null, null, 0, 2);
            assertEquals(1, stats.getPrepareStatementCount());
            assertEquals(0, stats.getEntityLoadCount());
            assertTrue(queue.hasNext());
            assertEquals(service.listEmployeeSummaries(null, null, 0, 2).content(), queue.content());
        } finally {
            stats.setStatisticsEnabled(false);
        }
        var filtered = service.employeeQueue(OrderStatus.PENDING, OrderType.DELIVERY, 0, 2);
        assertEquals(List.of(1008L, 1001L), filtered.content().stream().map(OrderSummary::id).toList());
        assertFalse(filtered.hasNext());
        assertFalse(service.employeeQueue(null, null, 2, 2).hasNext());
        assertTrue(service.employeeQueue(null, null, 3, 2).content().isEmpty());
        assertCode("VALIDATION_ERROR", () -> service.employeeQueue(null, null, 0, 101));
    }

    @Test void cartProjectionReadsCurrentFoodAndKeepsEmptyCartIdentityInOneQuery() {
        db.update("UPDATE foods SET status='INACTIVE', stock_quantity=0, price=9999 WHERE id=1");
        var stats = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
        stats.setStatisticsEnabled(true);
        try {
            stats.clear();
            var cart = carts.getCart(CUSTOMER);
            assertEquals(1, stats.getPrepareStatementCount());
            assertEquals(0, stats.getEntityLoadCount());
            assertEquals(1L, cart.id());
            assertEquals(CUSTOMER, cart.userId());
            assertEquals(List.of(1L, 2L, 14L), cart.items().stream().map(i -> i.food().id()).toList());
            var first = cart.items().getFirst();
            assertEquals(2, first.quantity());
            assertEquals(1L, first.id());
            assertEquals("INACTIVE", first.food().status());
            assertEquals(0, first.food().stockQuantity());
            assertEquals(new BigDecimal("9999.00"), first.food().price());
        } finally {
            stats.setStatisticsEnabled(false);
        }
        assertEquals(3L, carts.getCart(6L).id());
        assertTrue(carts.getCart(6L).items().isEmpty());
    }

    @Test void wordSearchUsesNameAndDescriptionAndLeavesSubstringSearchIntact() {
        db.update("""
                INSERT INTO foods (id, category_id, name, description, price, status) VALUES
                  (80,1,'Xoài 50%_!','Mẫu',5000,'ACTIVE'),
                  (81,2,'Sinh tố thử','Xoài',6000,'ACTIVE'),
                  (82,1,'Xoài xanh thử','Mẫu',4000,'INACTIVE')
                """);
        var first = foods.searchWords(" XOÀI ", null, new PageQuery(0, 1));
        assertEquals(2, first.totalElements());
        assertEquals(80L, first.content().getFirst().id());
        assertEquals(81L, foods.searchWords("xoài", null, new PageQuery(1, 1)).content().getFirst().id());
        assertEquals(1, foods.searchWords("xoài", 2L, null).totalElements());
        assertEquals(0, foods.searchWords("oài", null, null).totalElements());
        assertEquals(2, foods.searchFoods("OÀI", null).size());
        assertEquals(1, foods.searchFoods("50%_!", null).size());
        assertCode("VALIDATION_ERROR", () -> foods.searchWords("  ", null, null));
        assertCode("CATEGORY_NOT_FOUND", () -> foods.searchWords("xoài", 999L, null));
    }

    @Test void employeeSummaryMatchesFullPagesWithoutLoadingEntitiesOrItems() {
        db.update("UPDATE orders SET created_at = '2026-10-01 03:01:00' WHERE id IN (1001, 1002)");
        var stats = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
        stats.setStatisticsEnabled(true);
        try {
            stats.clear();
            var active = service.listEmployeeSummaries(null, null, 0, 2);
            assertEquals(2, stats.getPrepareStatementCount());
            assertEquals(0, stats.getEntityLoadCount());
            assertEquals(0, stats.getCollectionLoadCount());
            assertEquals(5, active.totalElements());
            assertEquals(List.of(1002L, 1001L), active.content().stream().map(OrderSummary::id).toList());
        } finally {
            stats.setStatisticsEnabled(false);
        }
        assertSummaryMatchesFull(null, OrderType.DELIVERY, 1);
        assertSummaryMatchesFull(OrderStatus.PENDING, null, 0);
        assertSummaryMatchesFull(OrderStatus.COMPLETED, OrderType.DINE_IN, 0);
        assertSummaryMatchesFull(null, null, 99);
        assertCode("VALIDATION_ERROR", () -> service.listEmployeeSummaries(null, null, Integer.MAX_VALUE, 2));
        assertCode("VALIDATION_ERROR", () -> service.listEmployeeSummaries(null, null, 0, 101));
    }

    private void assertSummaryMatchesFull(OrderStatus status, OrderType type, int page) {
        var full = service.list(EMPLOYEE, Role.EMPLOYEE, status, type, page, 2);
        var expected = full.content().stream().map(o -> new OrderSummary(o.id(), o.orderType(), o.status(),
                o.tableNumber(), o.createdAt(), o.updatedAt())).toList();
        assertEquals(new OrderPage<>(expected, page, 2, full.totalElements()),
                service.listEmployeeSummaries(status, type, page, 2));
    }

    @Test void employeeQueueCountsOnlyMatchingStatusesWithAndWithoutTypeFilter() {
        db.update("UPDATE orders SET status = 'LEGACY' WHERE id = 1005");

        var all = service.list(EMPLOYEE, Role.EMPLOYEE, null, null, 0, 2);
        var delivery = service.list(EMPLOYEE, Role.EMPLOYEE, null, OrderType.DELIVERY, 0, 2);
        var dineIn = service.list(EMPLOYEE, Role.EMPLOYEE, null, OrderType.DINE_IN, 1, 2);
        var completed = service.list(EMPLOYEE, Role.EMPLOYEE, OrderStatus.COMPLETED, null, 0, 2);
        assertEquals(List.of(1008L, 1001L), all.content().stream().map(order -> order.id()).toList());
        assertEquals(5, all.totalElements());
        assertEquals(3, delivery.totalElements());
        assertTrue(dineIn.content().isEmpty());
        assertEquals(2, dineIn.totalElements());
        assertEquals(1, completed.totalElements());
    }

    @Test void employeeStatusCountsMatchDatabaseForEachTypeIncludingEmptyPages() {
        for (var status : OrderStatus.values()) {
            long expected = db.queryForObject("SELECT COUNT(*) FROM orders WHERE status = ?", Long.class, status.name());
            assertEquals(expected, service.list(EMPLOYEE, Role.EMPLOYEE, status, null, 99, 2).totalElements());
            for (var type : OrderType.values()) {
                long filtered = db.queryForObject("SELECT COUNT(*) FROM orders WHERE status = ? AND order_type = ?",
                        Long.class, status.name(), type.name());
                assertEquals(filtered, service.list(EMPLOYEE, Role.EMPLOYEE, status, type, 99, 2).totalElements());
            }
        }
    }

    @Test void readCartFetchesItemsAndFoodInOneStatement() {
        var stats = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
        stats.setStatisticsEnabled(true);
        try {
            stats.clear();
            assertEquals(3, carts.getCart(CUSTOMER).items().size());
            assertEquals(1, stats.getPrepareStatementCount());
        } finally {
            stats.setStatisticsEnabled(false);
        }
    }

    private List<OrderPage<OrderDto>> orderSamples() {
        return List.of(
                service.list(EMPLOYEE, Role.EMPLOYEE, null, null, 0, 20),
                service.list(CUSTOMER, Role.CUSTOMER, null, null, 0, 20),
                service.list(EMPLOYEE, Role.EMPLOYEE, OrderStatus.COMPLETED, OrderType.DELIVERY, 0, 1),
                service.list(CUSTOMER, Role.CUSTOMER, null, OrderType.DINE_IN, 0, 1),
                service.list(EMPLOYEE, Role.EMPLOYEE, null, null, 99, 20));
    }

    @Test void checkoutPersistsSnapshotsUpdatesStockAndClearsCart() {
        int originalStock = stock(1);
        var order = service.create(CUSTOMER, dineIn());
        assertEquals(OrderStatus.PENDING, order.status());
        assertEquals("B05", order.tableNumber());
        assertEquals("Ít cay", order.note());
        assertEquals(List.of(1L, 2L, 14L), order.items().stream().map(item -> item.foodId()).toList());
        int quantity = order.items().stream().filter(item -> item.foodId() == 1).findFirst().orElseThrow().quantity();
        assertEquals(originalStock - quantity, stock(1));
        assertEquals(0, db.queryForObject("SELECT COUNT(*) FROM cart_items WHERE cart_id = 1", Integer.class));
        assertEquals(1, db.queryForObject("SELECT COUNT(*) FROM carts WHERE id = 1", Integer.class));
        assertEquals(0, order.totalAmount().compareTo(total(order.id())));
        assertEquals("DINE_IN", db.queryForObject("SELECT order_type FROM orders WHERE id = ?", String.class, order.id()));
        db.update("UPDATE foods SET name = 'Tên mới sau checkout', price = price + 1000 WHERE id = 1");
        var read = service.get(CUSTOMER, Role.CUSTOMER, order.id());
        assertEquals(order.items(), read.items());
        assertEquals(order.totalAmount(), read.totalAmount());
        assertEquals(order.createdAt(), read.createdAt());
    }

    @Test void bulkRowsMapToOriginalCustomersAndMatchPersistedDto() {
        var commands = List.of(new OrderService.CheckoutCommand(5,service.validate(dineIn())),
                new OrderService.CheckoutCommand(4,service.validate(dineIn())));
        var result = service.createBatch(commands);
        assertEquals(List.of(5L,4L),result.stream().map(OrderDto::userId).toList());
        for (OrderDto dto : result) assertEquals(dto,service.get(dto.userId(),Role.CUSTOMER,dto.id()));
        assertEquals(0, db.queryForObject("SELECT COUNT(*) FROM cart_items",Integer.class));
    }

    @Test void invalidStockRestoresAllCartsAndRollsBackHeadersAndReservations() {
        int originalStock = stock(1);
        db.update("UPDATE foods SET stock_quantity=0 WHERE id=14");
        var commands = List.of(new OrderService.CheckoutCommand(5,service.validate(dineIn())),
                new OrderService.CheckoutCommand(4,service.validate(dineIn())));
        assertThrows(BusinessException.class, () -> service.createBatch(commands));
        assertEquals(originalStock,stock(1));
        assertEquals(6,db.queryForObject("SELECT COUNT(*) FROM cart_items",Integer.class));
        assertEquals(8,db.queryForObject("SELECT COUNT(*) FROM orders",Integer.class));
    }

    @Test void checkoutPersistsTenItemsAndSameTransactionReadsThemInCartOrder() {
        db.update("DELETE ci FROM cart_items ci JOIN carts c ON c.id=ci.cart_id WHERE c.user_id=?", CUSTOMER);
        db.update("UPDATE foods SET stock_quantity=100 WHERE id BETWEEN 1 AND 10");
        for (long id = 1; id <= 10; id++) carts.addToCart(CUSTOMER, new AddToCartRequest(id, 1));
        transactions.executeWithoutResult(tx -> {
            var created = service.create(CUSTOMER, dineIn());
            assertEquals(10, created.items().size());
            assertEquals(java.util.stream.LongStream.rangeClosed(1, 10).boxed().toList(),
                    created.items().stream().map(item -> item.foodId()).toList());
            assertEquals(created.items(), service.get(CUSTOMER, Role.CUSTOMER, created.id()).items());
            assertEquals(10, db.queryForObject("SELECT COUNT(*) FROM order_items WHERE order_id=?", Integer.class, created.id()));
        });
        assertEquals(10, db.queryForObject("SELECT COUNT(*) FROM order_items WHERE order_id=(SELECT MAX(id) FROM orders)", Integer.class));
    }

    @Test void failureAfterBulkItemInsertRollsBackStockOrderAndCart() {
        carts.addToCart(CUSTOMER, new AddToCartRequest(3L, 1));
        int beforeStock = stock(1);
        int beforeCart = db.queryForObject("SELECT COUNT(*) FROM cart_items WHERE cart_id=1", Integer.class);
        doAnswer(call -> { call.callRealMethod(); throw new IllegalStateException("failure after insert"); })
                .when(itemWrites).insertAndReload(any(), anyList());
        assertThrows(RuntimeException.class, () -> service.create(CUSTOMER, dineIn()));
        assertEquals(beforeStock, stock(1));
        assertEquals(beforeCart, db.queryForObject("SELECT COUNT(*) FROM cart_items WHERE cart_id=1", Integer.class));
        assertEquals(8, db.queryForObject("SELECT COUNT(*) FROM orders", Integer.class));
        assertEquals(16, db.queryForObject("SELECT COUNT(*) FROM order_items", Integer.class));
    }

    @Test void checkoutPersistsMoreItemsThanOneBulkChunk() {
        db.update("DELETE ci FROM cart_items ci JOIN carts c ON c.id=ci.cart_id WHERE c.user_id=?", CUSTOMER);
        for (long id = 20001; id <= 20101; id++) {
            db.update("INSERT INTO foods (id, category_id, name, price, stock_quantity, status) VALUES (?, 1, ?, 100, 10, 'ACTIVE')", id, "Bulk " + id);
            db.update("INSERT INTO cart_items (cart_id, food_id, quantity) VALUES (1, ?, 1)", id);
        }
        var order = service.create(CUSTOMER, dineIn());
        assertEquals(101, order.items().size());
        assertEquals(20001L, order.items().getFirst().foodId());
        assertEquals(20101L, order.items().getLast().foodId());
        assertEquals(101, db.queryForObject("SELECT COUNT(*) FROM order_items WHERE order_id=?", Integer.class, order.id()));
    }

    @Test void timestampsAreStoredAsUtcWallClock() {
        assertEquals("+00:00", db.queryForObject("SELECT @@session.time_zone", String.class));
        var order = service.create(CUSTOMER, dineIn());
        var stored = db.queryForObject("SELECT created_at FROM orders WHERE id = ?", LocalDateTime.class, order.id());
        assertEquals(order.createdAt(), stored.toInstant(ZoneOffset.UTC));
        assertTrue(Duration.between(stored.toInstant(ZoneOffset.UTC), Instant.now()).abs().toMinutes() < 2,
                "created_at phải là giờ UTC hiện tại, không lệch theo múi giờ JVM");
        var confirmed = service.confirm(EMPLOYEE, order.id());
        var confirmedAt = db.queryForObject("SELECT confirmed_at FROM orders WHERE id = ?", LocalDateTime.class, order.id());
        assertEquals(confirmed.confirmedAt(), confirmedAt.toInstant(ZoneOffset.UTC));
    }

    @Test void cartClearFailureRollsBackHeaderItemsStockAndCart() {
        int originalStock = stock(1);
        int originalCartItems = db.queryForObject("SELECT COUNT(*) FROM cart_items WHERE cart_id = 1", Integer.class);
        doAnswer(call -> {
            call.callRealMethod();
            throw new IllegalStateException("Synthetic cart failure");
        }).when(cartTarget()).clearCart(anyLong());
        assertThrows(IllegalStateException.class, () -> service.create(CUSTOMER, dineIn()));
        assertEquals(8, db.queryForObject("SELECT COUNT(*) FROM orders", Integer.class));
        assertEquals(16, db.queryForObject("SELECT COUNT(*) FROM order_items", Integer.class));
        assertEquals(originalStock, stock(1));
        assertEquals(originalCartItems, db.queryForObject("SELECT COUNT(*) FROM cart_items WHERE cart_id = 1", Integer.class));
    }

    @Test void unavailableOrMissingFoodRollsBackEarlierReservations() {
        int stock1 = stock(1);
        db.update("UPDATE foods SET status = 'INACTIVE' WHERE id = 14");
        assertCode("FOOD_UNAVAILABLE", () -> service.create(CUSTOMER, dineIn()));
        assertEquals(stock1, stock(1));
        assertEquals(3, db.queryForObject("SELECT COUNT(*) FROM cart_items WHERE cart_id = 1", Integer.class));
        db.update("UPDATE foods SET status = 'ACTIVE', stock_quantity = 1 WHERE id = 14");
        assertCode("INSUFFICIENT_STOCK", () -> service.create(CUSTOMER, dineIn()));
        assertEquals(stock1, stock(1));
        assertEquals(1, stock(14));
        assertEquals(8, db.queryForObject("SELECT COUNT(*) FROM orders", Integer.class));
    }

    @Test void customerScopeEmployeeFiltersAndBothServingFlowsUseRealMysql() {
        var own = service.list(CUSTOMER, Role.CUSTOMER, null, null, 0, 20);
        assertTrue(own.content().stream().allMatch(order -> order.userId() == 4));
        assertEquals(db.queryForObject("SELECT COUNT(*) FROM orders WHERE user_id = 4", Long.class), own.totalElements());
        assertEquals(own.totalElements(), own.content().size());
        var newestFirst = own.content().stream().map(order -> order.createdAt()).toList();
        assertEquals(newestFirst.stream().sorted(java.util.Comparator.reverseOrder()).toList(), newestFirst);
        var active = service.list(EMPLOYEE, Role.EMPLOYEE, null, null, 0, 20);
        assertEquals(5, active.totalElements());
        assertTrue(active.content().stream().noneMatch(order ->
                order.status() == OrderStatus.COMPLETED || order.status() == OrderStatus.CANCELLED));
        assertTrue(service.list(EMPLOYEE, Role.EMPLOYEE, OrderStatus.SHIPPING, OrderType.DINE_IN, 0, 20).content().isEmpty());
        assertTrue(service.list(EMPLOYEE, Role.EMPLOYEE, null, OrderType.DELIVERY, 0, 20).content().stream()
                .allMatch(order -> order.orderType() == OrderType.DELIVERY));
        var page = service.list(CUSTOMER, Role.CUSTOMER, null, null, 0, 1);
        assertEquals(1, page.content().size());
        assertEquals(own.totalElements(), page.totalElements());
        var second = service.list(CUSTOMER, Role.CUSTOMER, null, null, 1, 1);
        assertEquals(own.content().get(1).id(), second.content().getFirst().id());
        assertTrue(service.list(CUSTOMER, Role.CUSTOMER, null, null, 1000, 20).content().isEmpty());
        assertEquals(OrderStatus.PROCESSING, service.updateStatus(EMPLOYEE, 1002, OrderStatus.PROCESSING).status());
        assertCode("INVALID_ORDER_TRANSITION", () -> service.updateStatus(EMPLOYEE, 1002, OrderStatus.SHIPPING));
        assertEquals(OrderStatus.COMPLETED, service.updateStatus(EMPLOYEE, 1002, OrderStatus.COMPLETED).status());
        var confirmed = service.confirm(EMPLOYEE, 1008);
        assertEquals(2L, confirmed.confirmedBy());
        assertNotNull(confirmed.confirmedAt());
        service.updateStatus(EMPLOYEE, 1008, OrderStatus.PROCESSING);
        service.updateStatus(EMPLOYEE, 1008, OrderStatus.SHIPPING);
        assertNotNull(service.updateStatus(EMPLOYEE, 1008, OrderStatus.COMPLETED).completedAt());
        assertEquals("COMPLETED", db.queryForObject("SELECT status FROM orders WHERE id = 1008", String.class));
        assertEquals(2L, db.queryForObject("SELECT confirmed_by FROM orders WHERE id = 1008", Long.class));
    }

    @Test void employeeCancellationKeepsConfirmationAndRollsBackIfSavingFails() {
        int originalStock = stock(13);
        var cancelled = service.updateStatus(EMPLOYEE, 1003, OrderStatus.CANCELLED);
        assertEquals(OrderStatus.CANCELLED, cancelled.status());
        assertNotNull(cancelled.confirmedBy());
        assertNotNull(cancelled.confirmedAt());
        assertNotNull(cancelled.cancelledAt());
        assertEquals(originalStock + 2, stock(13));
        int before = stock(1);
        assertThrows(RuntimeException.class, () -> transactions.executeWithoutResult(status -> {
            service.cancel(CUSTOMER, 1001);
            throw new IllegalStateException("Synthetic failure after save");
        }));
        assertEquals(before, stock(1));
        assertEquals(OrderStatus.PENDING, service.get(CUSTOMER, Role.CUSTOMER, 1001).status());
    }

    @Test void cancellationRestoresStockOfFoodThatStoppedSelling() {
        int originalStock = stock(1);
        db.update("UPDATE foods SET status = 'INACTIVE' WHERE id = 1");
        service.cancel(CUSTOMER, 1001);
        assertEquals(originalStock + 2, stock(1));
        assertEquals("CANCELLED", db.queryForObject("SELECT status FROM orders WHERE id = 1001", String.class));
    }

    @Test void missingOrEmptyCartsDoNotCreateOrders() {
        db.update("DELETE FROM carts WHERE user_id = 6");
        assertCode("EMPTY_CART", () -> service.create(6, dineIn()));
        assertEquals(0, cartRows(6));
        db.update("DELETE FROM cart_items WHERE cart_id = 1");
        assertCode("EMPTY_CART", () -> service.create(CUSTOMER, dineIn()));
        assertEquals(8, db.queryForObject("SELECT COUNT(*) FROM orders", Integer.class));
    }

    @Test void userWithoutCartSeesEmptyCartAndReadsDoNotInsertRows() {
        db.update("DELETE FROM carts WHERE user_id = 6");
        var cart = carts.getCart(6L);
        assertNull(cart.id());
        assertEquals(6L, cart.userId());
        assertTrue(cart.items().isEmpty());
        assertEquals(0, cartRows(6));
        assertEquals("CART_ITEM_NOT_FOUND", assertThrows(BusinessException.class,
                () -> carts.updateCartItem(6L, 1L, new UpdateCartItemRequest(2))).code());
        assertEquals("CART_ITEM_NOT_FOUND", assertThrows(BusinessException.class,
                () -> carts.removeCartItem(6L, 1L)).code());
        assertEquals(0, cartRows(6));
        assertEquals(2, db.queryForObject("SELECT quantity FROM cart_items WHERE id = 1", Integer.class));
        carts.addToCart(6L, add(5, 1));
        assertEquals(1, cartRows(6));
    }

    @Test void cartCrudFeedsDeliveryCheckoutAndProtectsOtherOwners() {
        var cart = carts.addToCart(4L, add(5, 2));
        var tea = cart.items().stream().filter(item -> item.food().id() == 5).findFirst().orElseThrow();
        assertNotNull(tea.id());
        assertEquals("ACTIVE", tea.food().status());
        var update = new UpdateCartItemRequest(3);
        carts.updateCartItem(4L, tea.id(), update);
        assertEquals("CART_ITEM_NOT_FOUND", assertThrows(BusinessException.class,
                () -> carts.removeCartItem(5L, tea.id())).code());
        assertEquals("CART_ITEM_NOT_FOUND", assertThrows(BusinessException.class,
                () -> carts.updateCartItem(5L, tea.id(), update)).code());
        carts.removeCartItem(4L, 2L);
        int before = stock(5);
        var order = service.create(CUSTOMER, new CreateOrderRequest(
                OrderType.DELIVERY, null, "Khách", "0900000004", "Địa chỉ", PaymentMethod.COD, null));
        assertEquals(3, order.items().stream().filter(item -> item.foodId() == 5).findFirst().orElseThrow().quantity());
        assertFalse(order.items().stream().anyMatch(item -> item.foodId() == 2));
        assertEquals(before - 3, stock(5));
        assertTrue(carts.getCart(4L).items().isEmpty());
        assertEquals(3, carts.getCart(5L).items().size());
    }

    @Test void cartShowsFoodThatStoppedSellingButCannotAddIt() {
        db.update("UPDATE foods SET status = 'INACTIVE' WHERE id = 2");
        var item = carts.getCart(4L).items().stream().filter(i -> i.food().id() == 2).findFirst().orElseThrow();
        assertEquals("INACTIVE", item.food().status());
        assertEquals("FOOD_UNAVAILABLE", assertThrows(BusinessException.class, () -> carts.addToCart(4L, add(2, 1))).code());
        assertEquals("FOOD_NOT_FOUND", assertThrows(BusinessException.class, () -> carts.addToCart(4L, add(999, 1))).code());
        assertEquals(1, db.queryForObject("SELECT quantity FROM cart_items WHERE cart_id = 1 AND food_id = 2", Integer.class));
    }

    @Test void cartTimestampsComeFromMysql() {
        db.update("DELETE FROM carts WHERE user_id = 6");
        carts.addToCart(6L, add(5, 1));
        var item = carts.getCart(6L).items().getFirst();
        var update = new UpdateCartItemRequest(4);
        carts.updateCartItem(6L, item.id(), update);
        carts.addToCart(6L, add(1, 1));
        carts.removeCartItem(6L, item.id());
        assertEquals(Boolean.TRUE, db.queryForObject("""
                SELECT updated_at >= created_at AND TIMESTAMPDIFF(SECOND, updated_at, NOW(6)) < 60
                FROM carts WHERE user_id = 6""", Boolean.class));
        assertEquals(Boolean.TRUE, db.queryForObject("""
                SELECT ci.updated_at >= ci.created_at AND TIMESTAMPDIFF(SECOND, ci.created_at, NOW(6)) < 60
                FROM cart_items ci JOIN carts c ON c.id = ci.cart_id WHERE c.user_id = 6""", Boolean.class));
    }

    @Test void quantityOverflowDoesNotChangeCart() {
        db.update("UPDATE cart_items SET quantity = ? WHERE id = 1", Integer.MAX_VALUE);
        var error = assertThrows(BusinessException.class, () -> carts.addToCart(4L, add(1, 1)));
        assertEquals(BusinessException.Type.INVALID, error.type());
        assertEquals(Integer.MAX_VALUE, db.queryForObject("SELECT quantity FROM cart_items WHERE id = 1", Integer.class));
    }

    @Test void cartWriteAndCheckoutRollBackTogether() {
        int before = stock(5);
        assertThrows(IllegalStateException.class, () -> transactions.executeWithoutResult(status -> {
            carts.addToCart(4L, add(5, 2));
            service.create(CUSTOMER, dineIn());
            throw new IllegalStateException("rollback cart and checkout");
        }));
        assertEquals(before, stock(5));
        assertEquals(3, carts.getCart(4L).items().size());
        assertEquals(8, db.queryForObject("SELECT COUNT(*) FROM orders", Integer.class));
    }

    private static AddToCartRequest add(long foodId, int quantity) {
        return new AddToCartRequest(foodId, quantity);
    }

    private int stock(long id) { return db.queryForObject("SELECT stock_quantity FROM foods WHERE id = ?", Integer.class, id); }

    private int cartRows(long userId) {
        return db.queryForObject("SELECT COUNT(*) FROM carts WHERE user_id = ?", Integer.class, userId);
    }

    private BigDecimal total(long orderId) {
        return db.queryForObject("SELECT COALESCE(SUM(unit_price * quantity), 0) FROM order_items WHERE order_id = ?",
                BigDecimal.class, orderId);
    }
}
