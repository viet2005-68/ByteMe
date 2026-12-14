package org.example.consistency;

import org.example.TestAuthKeys;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.MySQLContainer;

import java.util.List;
import java.util.Objects;

@SpringBootTest
@ActiveProfiles("test")
abstract class AbstractIntegrationTest {
    // Một container cho mọi lớp con, chạy tới hết JVM (Ryuk dọn). Không dùng @Container: extension
    // dừng container sau lớp đầu tiên, lớp sau khởi động lại ở cổng khác nhưng Spring dùng lại
    // context đã cache với URL cũ, khiến pool không tạo được kết nối.
    static final MySQLContainer<?> MYSQL = new MySQLContainer<>("mysql:8.4")
            .withDatabaseName("byteme_consistency").withCommand("--log-bin-trust-function-creators=1").withInitScript("db/schema.sql");
    static { MYSQL.start(); }

    @DynamicPropertySource static void database(DynamicPropertyRegistry properties) {
        properties.add("spring.datasource.url", MYSQL::getJdbcUrl);
        properties.add("spring.datasource.username", MYSQL::getUsername);
        properties.add("spring.datasource.password", MYSQL::getPassword);
        TestAuthKeys.register(properties);
    }

    @Autowired JdbcTemplate db;

    @BeforeEach void seed() {
        for (String table : List.of("checkout_idempotency", "order_items", "orders", "cart_items", "carts", "foods", "categories", "users"))
            db.update("DELETE FROM " + table);
        new ResourceDatabasePopulator(new ClassPathResource("db/seed.sql"))
                .execute(Objects.requireNonNull(db.getDataSource()));
    }

    int stock(long foodId) {
        return db.queryForObject("SELECT stock_quantity FROM foods WHERE id = ?", Integer.class, foodId);
    }

    int sold(long foodId) {
        return db.queryForObject(
                "SELECT COALESCE(SUM(quantity), 0) FROM order_items WHERE food_id = ?",
                Integer.class, foodId);
    }

    int inOrder(Long orderId, long foodId) {
        if (orderId == null) return 0;
        return db.queryForObject(
                "SELECT COALESCE(SUM(quantity), 0) FROM order_items WHERE order_id = ? AND food_id = ?",
                Integer.class, orderId, foodId);
    }

    int inCart(long userId, long foodId) {
        return db.queryForObject("""
                SELECT COALESCE(SUM(ci.quantity), 0)
                FROM cart_items ci JOIN carts c ON ci.cart_id = c.id
                WHERE c.user_id = ? AND ci.food_id = ?""",
                Integer.class, userId, foodId);
    }

    void ensureBuyer(long userId) {
        if (db.queryForObject("SELECT COUNT(*) FROM users WHERE id = ?", Long.class, userId) > 0) return;
        db.update("""
                INSERT INTO users (id, full_name, email, phone, password_hash, role, status)
                VALUES (?, ?, ?, ?, ?, 'CUSTOMER', 'ACTIVE')""",
                userId, "Buyer " + userId, "buyer+" + userId + "@byteme.test",
                String.format("09%09d", userId),
                "$2b$10$G62Lilvg88zuj9uaBhyVS.6353AW89LP/D3PEnYridbRObApk.MfW");
    }
}
