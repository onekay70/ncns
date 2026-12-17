package io.nocode.framework.security;

import static org.assertj.core.api.Assertions.assertThat;

import com.jayway.jsonpath.JsonPath;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.env.Environment;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.ObjectMapper;

/**
 * Checks production hardening: global security headers, removal of the temporary
 * export/download endpoints, and in-memory login brute-force limiting.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class SecurityHardeningIntegrationTest {

    private static final Path DATA_DIRECTORY =
            Path.of("target/test-data/hardening-" + UUID.randomUUID()).toAbsolutePath();

    @DynamicPropertySource
    static void configure(DynamicPropertyRegistry registry) {
        registry.add("spring.boot.admin.client.enabled", () -> "false");
        registry.add("spring.thymeleaf.check-template-location", () -> "false");
        registry.add("app.database.embedded.data-dir", DATA_DIRECTORY::toString);
        registry.add("app.database.embedded.port", () -> "0");
    }

    @Autowired
    private Environment environment;

    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .build();

    private final ObjectMapper mapper = new ObjectMapper();

    private String baseUrl;

    @BeforeEach
    void setUp() {
        int port = Integer.parseInt(environment.getRequiredProperty("local.server.port"));
        baseUrl = "http://127.0.0.1:" + port;
    }

    @Test
    void responsesCarrySecurityHeaders() throws Exception {
        HttpResponse<String> index = request("GET", "/", null, null);
        assertThat(index.statusCode()).isEqualTo(200);
        assertSecurityHeaders(index);

        String csp = index.headers().firstValue("Content-Security-Policy").orElse("");
        assertThat(csp)
                .contains("default-src 'self'")
                .contains("script-src 'self'")
                .contains("style-src 'self' 'unsafe-inline'")
                .contains("frame-ancestors 'none'")
                .doesNotContain("unsafe-eval")
                .doesNotContain("http:")
                .doesNotContain("https:");

        for (String asset : new String[] {
                "/index.html", "/css/app.css", "/js/app.js",
                "/vendor/bootstrap/bootstrap.min.css",
                "/vendor/bootstrap/bootstrap.bundle.min.js",
                "/vendor/jquery/jquery.min.js"}) {
            HttpResponse<String> response = request("GET", asset, null, null);
            assertThat(response.statusCode()).as(asset).isEqualTo(200);
            assertSecurityHeaders(response);
        }

        HttpResponse<String> unauthorized = request("GET", "/api/auth/me", null, null);
        assertThat(unauthorized.statusCode()).isEqualTo(401);
        assertSecurityHeaders(unauthorized);

        HttpResponse<String> adminConsole = request("GET", "/admin", null, null);
        assertThat(adminConsole.statusCode()).isEqualTo(200);
    }

    @Test
    void temporaryExportAndPublicDownloadEndpointsAreGone() throws Exception {
        assertThat(request("GET", "/public-download/zip", null, null).statusCode()).isEqualTo(401);
        assertThat(request("HEAD", "/public-download/jar", null, null).statusCode()).isEqualTo(401);
        assertThat(request("GET", "/api/sys/export-source", null, null).statusCode()).isEqualTo(401);

        String adminToken = adminToken();
        assertThat(request("GET", "/public-download/zip", null, adminToken).statusCode()).isEqualTo(404);
        assertThat(request("GET", "/api/sys/export-source", null, adminToken).statusCode()).isEqualTo(404);
    }

    @Test
    void blocksIpAndUsernamePairAfterFiveFailedLogins() throws Exception {
        String username = "rl_probe_" + UUID.randomUUID().toString().substring(0, 8);

        for (int attempt = 1; attempt <= 5; attempt++) {
            HttpResponse<String> failed = login(username, "WrongPass1!");
            assertThat(failed.statusCode()).as("attempt " + attempt).isEqualTo(401);
            assertThat(contentType(failed)).contains("application/problem+json");
        }

        HttpResponse<String> blocked = login(username, "WrongPass1!");
        assertThat(blocked.statusCode()).isEqualTo(429);
        assertThat(contentType(blocked)).contains("application/problem+json");
        assertThat(blocked.body()).contains("Too many login attempts");
        String retryAfter = blocked.headers().firstValue("Retry-After").orElse("");
        assertThat(retryAfter).matches("\\d+");
        assertThat(Long.parseLong(retryAfter)).isBetween(1L, 900L);

        // A different username from the same IP is tracked independently.
        String otherUsername = "rl_other_" + UUID.randomUUID().toString().substring(0, 8);
        HttpResponse<String> other = login(otherUsername, "WrongPass1!");
        assertThat(other.statusCode()).isEqualTo(401);
    }

    private void assertSecurityHeaders(HttpResponse<?> response) {
        assertThat(response.headers().firstValue("Content-Security-Policy"))
                .as("Content-Security-Policy")
                .isPresent();
        assertThat(response.headers().firstValue("X-Frame-Options")).contains("DENY");
        assertThat(response.headers().firstValue("X-Content-Type-Options")).contains("nosniff");
    }

    private String adminToken() throws Exception {
        String body = mapper.writeValueAsString(Map.of("username", "admin", "password", "admin123"));
        HttpResponse<String> response = send(HttpRequest.newBuilder(URI.create(baseUrl + "/api/auth/login"))
                .timeout(Duration.ofSeconds(10))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
                .build());
        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
        return JsonPath.read(response.body(), "$.token");
    }

    private HttpResponse<String> login(String username, String password) throws Exception {
        String body = mapper.writeValueAsString(Map.of(
                "username", username,
                "password", password));
        return send(HttpRequest.newBuilder(URI.create(baseUrl + "/api/auth/login"))
                .timeout(Duration.ofSeconds(10))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
                .build());
    }

    private HttpResponse<String> request(String method, String path, String body, String token) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(baseUrl + path))
                .timeout(Duration.ofSeconds(10));
        if (token != null) {
            builder.header("Authorization", "Bearer " + token);
        }
        if ("HEAD".equals(method)) {
            builder.method("HEAD", HttpRequest.BodyPublishers.noBody());
        } else if ("GET".equals(method)) {
            builder.GET();
        } else {
            builder.header("Content-Type", "application/json");
            builder.method(method, HttpRequest.BodyPublishers.ofString(body == null ? "" : body, StandardCharsets.UTF_8));
        }
        return send(builder.build());
    }

    private HttpResponse<String> send(HttpRequest request) throws Exception {
        return http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    private static String contentType(HttpResponse<?> response) {
        return response.headers().firstValue("Content-Type").orElse("");
    }
}
