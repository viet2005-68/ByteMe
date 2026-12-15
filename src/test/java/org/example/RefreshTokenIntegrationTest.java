package org.example;

import java.util.*;
import java.util.concurrent.*;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.autoconfigure.web.servlet.MockMvcPrint;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.example.dto.LoginResult;
import org.example.repository.AccountRepository;
import org.example.service.RefreshTokenService;
import org.example.service.TokenIssuer;
import org.example.shared.api.AuthenticatedUser;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/** Refresh token trên MySQL thật: xoay vòng, phát hiện dùng lại, đăng xuất, hết hạn, tài khoản bị khóa. */
@ActiveProfiles("test")
@SpringBootTest(properties = "spring.cache.type=none")
@AutoConfigureMockMvc(print = MockMvcPrint.NONE)
@Testcontainers
class RefreshTokenIntegrationTest {
    @Container static final MySQLContainer<?> MYSQL = new MySQLContainer<>("mysql:8.4")
            .withDatabaseName("refresh_integration").withInitScript("db/schema.sql");

    @DynamicPropertySource static void config(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", MYSQL::getJdbcUrl);
        r.add("spring.datasource.username", MYSQL::getUsername);
        r.add("spring.datasource.password", MYSQL::getPassword);
        TestAuthKeys.register(r);
    }

    static final String EMAIL = "an.customer@byteme.example";
    static final String PASSWORD = "ByteMeDemo!2026";
    static boolean seeded;

    @Autowired MockMvc http;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate db;
    @Autowired JwtDecoder decoder;
    @Autowired RefreshTokenService sessions;
    @Autowired AccountRepository accounts;
    @Autowired TokenIssuer tokens;

    @BeforeEach void seed() {
        if (!seeded) {
            new ResourceDatabasePopulator(new ClassPathResource("db/seed.sql")).execute(Objects.requireNonNull(db.getDataSource()));
            seeded = true;
        }
    }

    JsonNode call(String path, Map<String, String> body, int expected) throws Exception {
        var result = http.perform(post(path).contentType("application/json").content(json.writeValueAsBytes(body))).andReturn();
        assertEquals(expected, result.getResponse().getStatus(), result.getResponse().getContentAsString());
        assertEquals("no-store", result.getResponse().getHeader("Cache-Control"));
        String text = result.getResponse().getContentAsString();
        return text.isEmpty() ? null : json.readTree(text);
    }

    String login() throws Exception {
        return call("/api/auth/token", Map.of("email", EMAIL, "password", PASSWORD), 200).path("refreshToken").asText();
    }

    JsonNode refresh(String token, int expected) throws Exception {
        return call("/api/auth/refresh", Map.of("refreshToken", token), expected);
    }

    @Test void loginIssuesRefreshTokenStoredOnlyAsHash() throws Exception {
        var body = call("/api/auth/token", Map.of("email", EMAIL, "password", PASSWORD), 200);
        String token = body.path("refreshToken").asText();
        assertEquals(43, token.length());
        assertEquals(14 * 24 * 3600, body.path("refreshExpiresIn").asLong());
        assertEquals(0, db.queryForObject("SELECT COUNT(*) FROM refresh_tokens WHERE token_hash = ?", Integer.class, token));
        assertTrue(db.queryForObject("SELECT COUNT(*) FROM refresh_tokens", Integer.class) >= 1);
    }

    @Test void refreshRotatesAndReturnsUsableAccessToken() throws Exception {
        String first = login();
        var body = refresh(first, 200);
        String second = body.path("refreshToken").asText();
        assertNotEquals(first, second);
        var jwt = decoder.decode(body.path("accessToken").asText());
        assertEquals(body.path("user").path("id").asText(), jwt.getSubject());
        assertEquals("CUSTOMER", jwt.getClaimAsString("role"));
        refresh(second, 200);
    }

    @Test void reusingARotatedTokenRevokesTheWholeFamily() throws Exception {
        String first = login();
        String second = refresh(first, 200).path("refreshToken").asText();
        assertEquals("INVALID_REFRESH_TOKEN", refresh(first, 401).path("code").asText());
        // Token mới nhất cùng họ cũng bị thu hồi: kẻ lấy được token cũ và chủ tài khoản đều phải đăng nhập lại.
        refresh(second, 401);
        // Phiên khác của cùng tài khoản không bị ảnh hưởng.
        refresh(login(), 200);
    }

    @Test void logoutRevokesFamilyAndIsIdempotent() throws Exception {
        String token = login();
        assertNull(call("/api/auth/logout", Map.of("refreshToken", token), 204));
        refresh(token, 401);
        call("/api/auth/logout", Map.of("refreshToken", token), 204);
        call("/api/auth/logout", Map.of("refreshToken", "not-a-token"), 204);
    }

    @Test void expiredAndMalformedTokensAreRejected() throws Exception {
        String token = login();
        db.update("UPDATE refresh_tokens SET expires_at = '2000-01-01 00:00:00' WHERE created_at = (SELECT m FROM (SELECT MAX(created_at) m FROM refresh_tokens) x)");
        refresh(token, 401);
        refresh("short", 401);
        refresh("é".repeat(43), 401);
        call("/api/auth/refresh", new HashMap<>(), 401);
    }

    @Test void inactiveAccountCannotRefresh() throws Exception {
        var inactive = accounts.findById(7).orElseThrow();
        var access = tokens.issue(new AuthenticatedUser(inactive.id(), inactive.role()));
        String token = sessions.start(new LoginResult(access, inactive)).refresh().value();
        assertEquals("ACCOUNT_NOT_ACTIVE", refresh(token, 403).path("code").asText());
        assertEquals(1, db.queryForObject("SELECT COUNT(*) FROM refresh_tokens WHERE user_id = 7 AND revoked_at IS NOT NULL", Integer.class));
    }

    @Test void concurrentRefreshWithSameTokenHasExactlyOneWinner() throws Exception {
        String token = login();
        var pool = Executors.newFixedThreadPool(8);
        var start = new CountDownLatch(1);
        List<Future<Integer>> results = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            results.add(pool.submit(() -> {
                start.await();
                return http.perform(post("/api/auth/refresh").contentType("application/json")
                        .content(json.writeValueAsBytes(Map.of("refreshToken", token)))).andReturn().getResponse().getStatus();
            }));
        }
        start.countDown();
        int ok = 0, rejected = 0;
        for (var f : results) {
            int status = f.get(30, TimeUnit.SECONDS);
            if (status == 200) ok++; else if (status == 401) rejected++;
        }
        pool.shutdown();
        assertEquals(1, ok);
        assertEquals(7, rejected);
    }
}
