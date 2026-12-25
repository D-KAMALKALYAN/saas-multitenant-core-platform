package com.saasplatform.ratelimit;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.Base64;
import java.util.TimeZone;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Drives real HTTP requests through the full servlet + security filter chain against a real
 * PostgreSQL (Testcontainers). A unit test of RateLimitFilter alone cannot catch wiring bugs
 * such as the filter running before the tenant is known.
 */
@Testcontainers
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class RateLimitIntegrationTest {

    private static final int LIMIT = 5;

    static {
        // Postgres 16 rejects the legacy zone id "Asia/Calcutta" that some JVMs report.
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"));
    }

    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16");

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        r.add("spring.datasource.username", POSTGRES::getUsername);
        r.add("spring.datasource.password", POSTGRES::getPassword);
        r.add("app.jwt.secret", () -> Base64.getEncoder()
                .encodeToString("integration-test-secret-integration-test".getBytes()));
        r.add("app.bootstrap.enabled", () -> "false");
        r.add("app.bootstrap.admin-password", () -> "unused");
        r.add("app.rate-limit.plans.basic", () -> String.valueOf(LIMIT));
    }

    @LocalServerPort int port;
    @Autowired JdbcTemplate jdbc;

    private final HttpClient http = HttpClient.newHttpClient();
    private String accessToken;

    @BeforeEach
    void seedTenantAndLogin() throws Exception {
        String slug = "t" + UUID.randomUUID().toString().substring(0, 8);
        UUID tenantId = UUID.randomUUID();
        jdbc.update("INSERT INTO tenants(id,created_at,email,name,plan,slug,status,updated_at) "
                + "VALUES (?,now(),?,?,?,?,?,now())",
                tenantId, slug + "@x.io", slug, "BASIC", slug, "ACTIVE");
        jdbc.update("INSERT INTO users(id,tenant_id,first_name,last_name,email,password,role,status,created_at,updated_at) "
                + "VALUES (?,?,?,?,?,?,?,?,now(),now())",
                UUID.randomUUID(), tenantId, "A", "B", "admin@" + slug + ".io",
                new BCryptPasswordEncoder(10).encode("Passw0rd!"), "ADMIN", "ACTIVE");

        var login = send("POST", "/api/v1/auth/login",
                "{\"email\":\"admin@" + slug + ".io\",\"password\":\"Passw0rd!\",\"slug\":\"" + slug + "\"}", null);
        assertThat(login.statusCode()).isEqualTo(200);
        accessToken = login.body().replaceAll(".*\"accessToken\"\\s*:\\s*\"([^\"]+)\".*", "$1");
    }

    @Test
    void authenticatedTenantIsThrottledAfterPlanLimit() throws Exception {
        for (int i = 1; i <= LIMIT; i++) {
            var r = send("GET", "/api/v1/users", null, accessToken);
            assertThat(r.statusCode()).as("request %d should be allowed", i).isEqualTo(200);
        }

        var blocked = send("GET", "/api/v1/users", null, accessToken);

        assertThat(blocked.statusCode()).as("request %d should be rate limited", LIMIT + 1).isEqualTo(429);
        assertThat(blocked.headers().firstValue("Retry-After")).isPresent();
    }

    private HttpResponse<String> send(String method, String path, String body, String bearer) throws Exception {
        var b = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .header("Content-Type", "application/json");
        if (bearer != null) b.header("Authorization", "Bearer " + bearer);
        b.method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                : HttpRequest.BodyPublishers.ofString(body));
        return http.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }
}
