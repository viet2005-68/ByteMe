package org.example;

import org.junit.jupiter.api.Nested;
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
import static org.hamcrest.Matchers.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** SEC-01, SEC-02, SEC-05 trong docs/security-report.md. */
class SecurityHardeningIntegrationTest {
    // Hai lớp @Nested dùng hai context (profile khác nhau) trên cùng một container.
    static final MySQLContainer<?> MYSQL = new MySQLContainer<>("mysql:8.4")
            .withDatabaseName("hardening").withCommand("--log-bin-trust-function-creators=1").withInitScript("db/schema.sql");
    static { MYSQL.start(); }

    @DynamicPropertySource static void config(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", MYSQL::getJdbcUrl);
        r.add("spring.datasource.username", MYSQL::getUsername);
        r.add("spring.datasource.password", MYSQL::getPassword);
        TestAuthKeys.register(r);
    }

    @Nested @SpringBootTest @AutoConfigureMockMvc(print = MockMvcPrint.NONE) @ActiveProfiles("test")
    class DefaultProfile {
        @Autowired MockMvc http;

        @Test void swaggerUiIsServedWithCsp() throws Exception {
            http.perform(get("/swagger-ui/index.html"))
                    .andExpect(status().isOk())
                    .andExpect(header().string("Content-Security-Policy", containsString("script-src 'self'")))
                    .andExpect(header().string("Content-Security-Policy", not(containsString("script-src 'self' 'unsafe-inline'"))))
                    .andExpect(header().string("Content-Security-Policy", containsString("frame-ancestors 'none'")));
            // SEC-01: bundle phục vụ ra là swagger-ui 5.36.0, không còn DOMPurify 3.3.2.
            http.perform(get("/swagger-ui/swagger-ui-bundle.js"))
                    .andExpect(status().isOk())
                    .andExpect(content().string(not(containsString("DOMPurify.version=\"3.3.2\""))));
        }

        @Test void apiResponsesCarryCsp() throws Exception {
            http.perform(get("/api/foods"))
                    .andExpect(status().isOk())
                    .andExpect(header().string("Content-Security-Policy", startsWith("default-src 'none'")));
            http.perform(get("/api/cart"))
                    .andExpect(status().isUnauthorized())
                    .andExpect(header().exists("Content-Security-Policy"));
        }

        @Test void directErrorRequestIsA404InStandardShape() throws Exception {
            http.perform(get("/error"))
                    .andExpect(status().isNotFound())
                    .andExpect(header().string("Cache-Control", "no-store"))
                    .andExpect(jsonPath("$.status").value(404))
                    .andExpect(jsonPath("$.code").value("NOT_FOUND"))
                    .andExpect(jsonPath("$.path").value("/error"))
                    .andExpect(jsonPath("$.error").doesNotExist());
        }

        @Test void forwardedContainerErrorsKeepTheirStatus() throws Exception {
            http.perform(get("/error")
                            .requestAttr("jakarta.servlet.error.status_code", 500)
                            .requestAttr("jakarta.servlet.error.request_uri", "/api/foods"))
                    .andExpect(status().isInternalServerError())
                    .andExpect(jsonPath("$.code").value("INTERNAL_ERROR"))
                    .andExpect(jsonPath("$.path").value("/api/foods"))
                    .andExpect(jsonPath("$.message").value("Đã xảy ra lỗi hệ thống."));
            http.perform(get("/error").requestAttr("jakarta.servlet.error.status_code", 999))
                    .andExpect(status().isInternalServerError())
                    .andExpect(jsonPath("$.status").value(500));
        }
    }

    @Nested @SpringBootTest @AutoConfigureMockMvc(print = MockMvcPrint.NONE) @ActiveProfiles({"test", "prod"})
    class ProdProfile {
        @Autowired MockMvc http;

        @Test void swaggerAndApiDocsAreDisabled() throws Exception {
            for (String path : new String[]{"/swagger-ui/index.html", "/swagger-ui.html", "/v3/api-docs/swagger-config", "/openapi.yaml"})
                http.perform(get(path))
                        .andExpect(status().isNotFound())
                        .andExpect(jsonPath("$.code").value("NOT_FOUND"));
            http.perform(get("/api/foods")).andExpect(status().isOk());
        }
    }
}
