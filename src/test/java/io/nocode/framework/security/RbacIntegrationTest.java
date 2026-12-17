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
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.ObjectMapper;

/** End-to-end checks for login, JWTs, SUPER_ADMIN schema protection and per-module CRUD grants. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class RbacIntegrationTest {

    private static final Path DATA_DIRECTORY =
            Path.of("target/test-data/rbac-" + UUID.randomUUID()).toAbsolutePath();

    @DynamicPropertySource
    static void configure(DynamicPropertyRegistry registry) {
        registry.add("spring.boot.admin.client.enabled", () -> "false");
        registry.add("spring.thymeleaf.check-template-location", () -> "false");
        registry.add("app.database.embedded.data-dir", DATA_DIRECTORY::toString);
        registry.add("app.database.embedded.port", () -> "0");
    }

    @Autowired
    private Environment environment;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private PasswordEncoder passwordEncoder;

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
    void loginMeAndTokenValidation() throws Exception {
        HttpResponse<String> badLogin = login("admin", "not-the-password");
        assertThat(badLogin.statusCode()).isEqualTo(401);
        assertThat(contentType(badLogin)).contains("application/problem+json");
        assertThat(badLogin.body()).doesNotContain("admin123");

        HttpResponse<String> forgedUser = login("nobody", "admin123");
        assertThat(forgedUser.statusCode()).isEqualTo(401);

        HttpResponse<String> noToken = request("GET", "/api/auth/me", null, null);
        assertThat(noToken.statusCode()).isEqualTo(401);
        assertThat(contentType(noToken)).contains("application/problem+json");

        assertThat(request("GET", "/api/data/permohonan_vendor", null, null).statusCode()).isEqualTo(401);
        assertThat(request("GET", "/api/sys/modules", null, null).statusCode()).isEqualTo(401);
        assertThat(request("GET", "/api/system/status", null, null).statusCode()).isEqualTo(401);

        // Public assets stay reachable without a token.
        assertThat(request("GET", "/", null, null).statusCode()).isEqualTo(200);
        assertThat(request("GET", "/index.html", null, null).statusCode()).isEqualTo(200);
        assertThat(request("GET", "/app.js", null, null).statusCode()).isEqualTo(200);
        assertThat(request("GET", "/vendor/bootstrap/bootstrap.min.css", null, null).statusCode()).isEqualTo(200);
        assertThat(request("GET", "/vendor/jquery/jquery.min.js", null, null).statusCode()).isEqualTo(200);

        HttpResponse<String> login = login("admin", "admin123");
        assertThat(login.statusCode()).as(login.body()).isEqualTo(200);
        assertThat(contentType(login)).contains("application/json");
        String token = JsonPath.read(login.body(), "$.token");
        assertThat(token).isNotBlank();
        assertThat((String) JsonPath.read(login.body(), "$.tokenType")).isEqualTo("Bearer");
        assertThat((String) JsonPath.read(login.body(), "$.expiresAt")).isNotBlank();
        assertThat((String) JsonPath.read(login.body(), "$.user.username")).isEqualTo("admin");
        assertThat((Boolean) JsonPath.read(login.body(), "$.user.superAdmin")).isTrue();
        List<String> roles = JsonPath.read(login.body(), "$.user.roles");
        assertThat(roles).contains("SUPER_ADMIN");
        assertThat((Object) JsonPath.read(login.body(), "$.permissions")).isNotNull();

        HttpResponse<String> me = request("GET", "/api/auth/me", null, token);
        assertThat(me.statusCode()).as(me.body()).isEqualTo(200);
        assertThat((String) JsonPath.read(me.body(), "$.username")).isEqualTo("admin");
        assertThat((Boolean) JsonPath.read(me.body(), "$.superAdmin")).isTrue();

        assertThat(request("GET", "/api/system/status", null, token).statusCode()).isEqualTo(200);

        // Tampered tokens and non-Bearer schemes are rejected with JSON 401.
        // Flip a character well inside the signature: the final base64url character only
        // carries padding bits, so changing it can decode to the same signature bytes.
        int tamperIndex = token.length() - 3;
        char original = token.charAt(tamperIndex);
        String tampered = token.substring(0, tamperIndex) + (original == 'a' ? 'b' : 'a')
                + token.substring(tamperIndex + 1);
        HttpResponse<String> tamperedResponse = request("GET", "/api/auth/me", null, tampered);
        assertThat(tamperedResponse.statusCode()).isEqualTo(401);
        assertThat(contentType(tamperedResponse)).contains("application/problem+json");

        HttpResponse<String> wrongScheme = rawRequest("GET", "/api/auth/me", null, "Basic abc");
        assertThat(wrongScheme.statusCode()).isEqualTo(401);
    }

    @Test
    void superAdminOwnsSchemaChangesAndModulePermissionsAreEnforcedDynamically() throws Exception {
        String adminToken = adminToken();
        String moduleName = "rbac_items";
        String tableName = "app_" + moduleName;
        String username = "rbac_viewer";
        String roleCode = "RBAC_VIEWER";

        try {
            HttpResponse<String> created = request("POST", "/api/sys/modules", """
                    {
                      "moduleName": "rbac_items",
                      "label": "RBAC Items",
                      "softDelete": false,
                      "fields": [
                        {"name": "name", "label": "Name", "type": "string", "required": true, "maxLength": 80}
                      ]
                    }
                    """, adminToken);
            assertThat(created.statusCode()).as(created.body()).isEqualTo(201);

            HttpResponse<String> seed = request("POST", "/api/data/" + moduleName,
                    "{\"name\":\"Seed item\"}", adminToken);
            assertThat(seed.statusCode()).as(seed.body()).isEqualTo(201);
            long seedId = ((Number) JsonPath.read(seed.body(), "$.id")).longValue();

            jdbcTemplate.update(
                    "insert into _sys_roles (role_code, role_name) values (?, 'RBAC Viewer')",
                    roleCode);
            UUID userId = jdbcTemplate.queryForObject("""
                    insert into _sys_users (username, password_hash, full_name, email, active)
                    values (?, ?, 'RBAC Viewer', 'viewer@example.test', true)
                    returning id
                    """, UUID.class, username, passwordEncoder.encode("viewer-pass-123"));
            jdbcTemplate.update("""
                    insert into _sys_user_roles (user_id, role_id)
                    select ?, id from _sys_roles where role_code = ?
                    """, userId, roleCode);

            HttpResponse<String> viewerLogin = login(username, "viewer-pass-123");
            assertThat(viewerLogin.statusCode()).as(viewerLogin.body()).isEqualTo(200);
            String viewerToken = JsonPath.read(viewerLogin.body(), "$.token");
            assertThat((Boolean) JsonPath.read(viewerLogin.body(), "$.user.superAdmin")).isFalse();
            List<String> roles = JsonPath.read(viewerLogin.body(), "$.user.roles");
            assertThat(roles).containsExactly(roleCode);

            // Any signed-in user may list modules, but only SUPER_ADMIN may modify schemas
            // or use the AI generator.
            assertThat(request("GET", "/api/sys/modules", null, viewerToken).statusCode()).isEqualTo(200);
            assertThat(request("POST", "/api/sys/modules", "{}", viewerToken).statusCode()).isEqualTo(403);
            assertThat(request("POST", "/api/sys/ai-generate", "{\"prompt\":\"vendors\"}", viewerToken)
                    .statusCode()).isEqualTo(403);

            // No grant yet: every data action is forbidden.
            assertThat(request("GET", "/api/data/" + moduleName, null, viewerToken).statusCode()).isEqualTo(403);

            grant(roleCode, moduleName, false, true, false, false);
            HttpResponse<String> viewerMe = request("GET", "/api/auth/me", null, viewerToken);
            assertThat(viewerMe.statusCode()).isEqualTo(200);
            assertThat((Boolean) JsonPath.read(viewerMe.body(),
                    "$.permissions." + moduleName + ".canRead")).isTrue();
            assertThat((Boolean) JsonPath.read(viewerMe.body(),
                    "$.permissions." + moduleName + ".canCreate")).isFalse();

            HttpResponse<String> listed = request("GET", "/api/data/" + moduleName, null, viewerToken);
            assertThat(listed.statusCode()).as(listed.body()).isEqualTo(200);
            assertThat(request("GET", "/api/data/" + moduleName + "/" + seedId, null, viewerToken)
                    .statusCode()).isEqualTo(200);
            assertThat(request("POST", "/api/data/" + moduleName, "{\"name\":\"Denied\"}", viewerToken)
                    .statusCode()).isEqualTo(403);
            assertThat(request("PUT", "/api/data/" + moduleName + "/" + seedId,
                    "{\"name\":\"Denied\"}", viewerToken).statusCode()).isEqualTo(403);
            assertThat(request("DELETE", "/api/data/" + moduleName + "/" + seedId, null, viewerToken)
                    .statusCode()).isEqualTo(403);

            // Granting permissions in the database takes effect without logging in again.
            grant(roleCode, moduleName, true, true, true, false);
            HttpResponse<String> viewerCreate = request("POST", "/api/data/" + moduleName,
                    "{\"name\":\"Viewer item\"}", viewerToken);
            assertThat(viewerCreate.statusCode()).as(viewerCreate.body()).isEqualTo(201);
            long viewerId = ((Number) JsonPath.read(viewerCreate.body(), "$.id")).longValue();
            assertThat(request("PUT", "/api/data/" + moduleName + "/" + viewerId,
                    "{\"name\":\"Viewer updated\"}", viewerToken).statusCode()).isEqualTo(200);
            assertThat(request("DELETE", "/api/data/" + moduleName + "/" + viewerId, null, viewerToken)
                    .statusCode()).isEqualTo(403);

            grant(roleCode, moduleName, true, true, true, true);
            assertThat(request("DELETE", "/api/data/" + moduleName + "/" + viewerId, null, viewerToken)
                    .statusCode()).isEqualTo(204);

            grant(roleCode, moduleName, false, false, false, false);
            assertThat(request("GET", "/api/data/" + moduleName, null, viewerToken).statusCode()).isEqualTo(403);

            // Deactivating the account invalidates its existing token on the next request.
            jdbcTemplate.update("update _sys_users set active = false where id = ?", userId);
            assertThat(request("GET", "/api/auth/me", null, viewerToken).statusCode()).isEqualTo(401);
            assertThat(login(username, "viewer-pass-123").statusCode()).isEqualTo(401);

            // SUPER_ADMIN bypasses module permission rows.
            assertThat(request("GET", "/api/data/" + moduleName, null, adminToken).statusCode()).isEqualTo(200);
        } finally {
            jdbcTemplate.execute("drop table if exists " + tableName);
            jdbcTemplate.update("delete from _sys_modules where module_key = ?", moduleName);
            jdbcTemplate.update("delete from _sys_roles where role_code = ?", roleCode);
            jdbcTemplate.update("delete from _sys_users where username = ?", username);
        }
    }

    private void grant(String roleCode, String moduleName,
                       boolean create, boolean read, boolean update, boolean delete) {
        jdbcTemplate.update("""
                insert into _sys_module_permissions
                    (role_code, module_name, can_create, can_read, can_update, can_delete)
                values (?, ?, ?, ?, ?, ?)
                on conflict (role_code, module_name) do update set
                    can_create = excluded.can_create,
                    can_read = excluded.can_read,
                    can_update = excluded.can_update,
                    can_delete = excluded.can_delete
                """, roleCode, moduleName, create, read, update, delete);
    }

    private String adminToken() throws Exception {
        HttpResponse<String> login = login("admin", "admin123");
        assertThat(login.statusCode()).as(login.body()).isEqualTo(200);
        return JsonPath.read(login.body(), "$.token");
    }

    private HttpResponse<String> login(String username, String password) throws Exception {
        String body = mapper.writeValueAsString(Map.of(
                "username", username,
                "password", password));
        return request("POST", "/api/auth/login", body, null);
    }

    private HttpResponse<String> request(String method, String path, String body, String token) throws Exception {
        return rawRequest(method, path, body, token == null ? null : "Bearer " + token);
    }

    private HttpResponse<String> rawRequest(String method, String path, String body, String authorization)
            throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(baseUrl + path))
                .timeout(Duration.ofSeconds(20));
        if (authorization != null) {
            builder.header("Authorization", authorization);
        }
        if (body != null) {
            builder.header("Content-Type", "application/json");
            builder.method(method, HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
        } else {
            builder.method(method, HttpRequest.BodyPublishers.noBody());
        }
        return http.send(builder.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    private static String contentType(HttpResponse<String> response) {
        return response.headers().firstValue("Content-Type").orElse("");
    }
}
