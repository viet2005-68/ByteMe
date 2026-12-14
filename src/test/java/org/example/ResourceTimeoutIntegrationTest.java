package org.example;

import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.autoconfigure.web.servlet.MockMvcPrint;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Pool cạn thì request phải nhận 503 + Retry-After sau connection-timeout, không treo 30 s rồi 500. */
@SpringBootTest(properties = {
        "spring.datasource.hikari.maximum-pool-size=1",
        "spring.datasource.hikari.minimum-idle=1",
        "spring.datasource.hikari.connection-timeout=250"})
@AutoConfigureMockMvc(print = MockMvcPrint.NONE)
@ActiveProfiles("test")
@Testcontainers
class ResourceTimeoutIntegrationTest {
    @Container static final MySQLContainer<?> MYSQL = new MySQLContainer<>("mysql:8.4")
            .withDatabaseName("timeouts").withCommand("--log-bin-trust-function-creators=1").withInitScript("db/schema.sql");

    @DynamicPropertySource static void config(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", MYSQL::getJdbcUrl);
        r.add("spring.datasource.username", MYSQL::getUsername);
        r.add("spring.datasource.password", MYSQL::getPassword);
        TestAuthKeys.register(r);
    }

    @Autowired MockMvc http;
    @Autowired DataSource dataSource;

    @Test void exhaustedPoolFailsFastWith503() throws Exception {
        http.perform(get("/api/foods")).andExpect(status().isOk());
        try (var held = dataSource.getConnection()) {
            long start = System.nanoTime();
            http.perform(get("/api/foods"))
                    .andExpect(status().isServiceUnavailable())
                    .andExpect(header().string("Retry-After", "1"))
                    .andExpect(jsonPath("$.code").value("SERVICE_UNAVAILABLE"));
            long millis = (System.nanoTime() - start) / 1_000_000;
            assertTrue(millis < 3_000, "phải trả lỗi sau ~250 ms, mất " + millis + " ms");
        }
        http.perform(get("/api/foods")).andExpect(status().isOk());
    }
}
