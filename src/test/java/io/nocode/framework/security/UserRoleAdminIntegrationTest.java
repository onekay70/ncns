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
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.ObjectMapper;

/**
 * End-to-end checks for the SUPER_ADMIN-only user, role and permission-matrix administration
 * API: access control, CRUD, password reset, active toggling, immediate permission effect and
 * self-protection invariants.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class UserRoleAdminIntegrationTest {

    private static final Path DATA_DIRECTORY =
            Path.of("target/test-data/access-admin-" + UUID.randomUUID()).toAbsolutePath();

    private static final String PASSWORD = "Passw0rd!x";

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
    void adminEndpointsRequireASuperAdminToken() throws Exception {
        for (String path : List.of("/api/sys/users", "/api/sys/roles", "/api/sys/permissions")) {
            HttpResponse<String> anonymous = request("GET", path, null, null);
            assertThat(anonymous.statusCode()).as(path).isEqualTo(401);
            assertThat(contentType(anonymous)).contains("application/problem+json");
        }
        assertThat(request("POST", "/api/sys/users", "{}", null).statusCode()).isEqualTo(401);
        assertThat(request("POST", "/api/sys/roles", "{}", null).statusCode()).isEqualTo(401);
        assertThat(request("PUT", "/api/sys/permissions/VIEWER", "{\"grants\":{}}", null).statusCode())
                .isEqualTo(401);

        String adminToken = adminToken();
        String roleCode = "AA_PLAIN";
        String username = "aa_plain";
        try {
            assertThat(request("POST", "/api/sys/roles",
                    "{\"roleCode\":\"" + roleCode + "\",\"roleName\":\"Plain User\"}", adminToken)
                    .statusCode()).isEqualTo(201);
            assertThat(request("POST", "/api/sys/users",
                    userJson(username, PASSWORD, List.of(roleCode)), adminToken).statusCode()).isEqualTo(201);

            HttpResponse<String> login = login(username, PASSWORD);
            assertThat(login.statusCode()).as(login.body()).isEqualTo(200);
            String token = JsonPath.read(login.body(), "$.token");
            assertThat((Boolean) JsonPath.read(login.body(), "$.user.superAdmin")).isFalse();

            // Non-admin users are forbidden from every administration endpoint.
            assertThat(request("GET", "/api/sys/users", null, token).statusCode()).isEqualTo(403);
            assertThat(request("GET", "/api/sys/users/" + UUID.randomUUID(), null, token).statusCode()).isEqualTo(403);
            assertThat(request("POST", "/api/sys/users", userJson("aa_other", PASSWORD, List.of()), token)
                    .statusCode()).isEqualTo(403);
            assertThat(request("PATCH", "/api/sys/users/" + UUID.randomUUID() + "/status",
                    "{\"active\":false}", token).statusCode()).isEqualTo(403);
            assertThat(request("POST", "/api/sys/users/" + UUID.randomUUID() + "/reset-password",
                    "{\"password\":\"AnotherPass1!\"}", token).statusCode()).isEqualTo(403);
            assertThat(request("DELETE", "/api/sys/users/" + UUID.randomUUID(), null, token).statusCode())
                    .isEqualTo(403);
            assertThat(request("GET", "/api/sys/roles", null, token).statusCode()).isEqualTo(403);
            assertThat(request("POST", "/api/sys/roles", "{\"roleCode\":\"X\",\"roleName\":\"X\"}", token)
                    .statusCode()).isEqualTo(403);
            assertThat(request("PUT", "/api/sys/roles/" + roleCode, "{\"roleName\":\"X\"}", token)
                    .statusCode()).isEqualTo(403);
            assertThat(request("DELETE", "/api/sys/roles/" + roleCode, null, token).statusCode()).isEqualTo(403);
            assertThat(request("GET", "/api/sys/permissions", null, token).statusCode()).isEqualTo(403);
            assertThat(request("PUT", "/api/sys/permissions/" + roleCode, "{\"grants\":{}}", token)
                    .statusCode()).isEqualTo(403);
        } finally {
            jdbcTemplate.update("delete from _sys_users where username = ?", username);
            jdbcTemplate.update("delete from _sys_roles where role_code = ?", roleCode);
        }
    }

    @Test
    void roleCrudValidatesAndProtectsAssignedOrBuiltInRoles() throws Exception {
        String adminToken = adminToken();
        String roleCode = "AA_MAKER";
        String username = "aa_maker";
        try {
            HttpResponse<String> created = request("POST", "/api/sys/roles",
                    "{\"roleCode\":\"" + roleCode + "\",\"roleName\":\"Maker\"}", adminToken);
            assertThat(created.statusCode()).as(created.body()).isEqualTo(201);
            assertThat((String) JsonPath.read(created.body(), "$.roleCode")).isEqualTo(roleCode);
            assertThat((String) JsonPath.read(created.body(), "$.roleName")).isEqualTo("Maker");
            assertThat(((Number) JsonPath.read(created.body(), "$.userCount")).longValue()).isZero();
            assertThat(created.headers().firstValue("Location").orElse("")).endsWith("/api/sys/roles/" + roleCode);

            // Duplicate code and invalid payloads are rejected with problem responses.
            HttpResponse<String> duplicate = request("POST", "/api/sys/roles",
                    "{\"roleCode\":\"" + roleCode + "\",\"roleName\":\"Again\"}", adminToken);
            assertThat(duplicate.statusCode()).isEqualTo(409);
            assertThat(contentType(duplicate)).contains("application/problem+json");

            HttpResponse<String> badCode = request("POST", "/api/sys/roles",
                    "{\"roleCode\":\"1 bad code\",\"roleName\":\"Maker\"}", adminToken);
            assertThat(badCode.statusCode()).isEqualTo(400);
            assertThat((List<String>) JsonPath.read(badCode.body(), "$.errors")).isNotEmpty();

            HttpResponse<String> noName = request("POST", "/api/sys/roles",
                    "{\"roleCode\":\"AA_NONAME\",\"roleName\":\"   \"}", adminToken);
            assertThat(noName.statusCode()).isEqualTo(400);
            assertThat(request("POST", "/api/sys/roles", "{not json", adminToken).statusCode()).isEqualTo(400);

            // Rename works; changing the immutable code is rejected.
            HttpResponse<String> renamed = request("PUT", "/api/sys/roles/" + roleCode,
                    "{\"roleName\":\"Application Maker\"}", adminToken);
            assertThat(renamed.statusCode()).as(renamed.body()).isEqualTo(200);
            assertThat((String) JsonPath.read(renamed.body(), "$.roleName")).isEqualTo("Application Maker");

            assertThat(request("PUT", "/api/sys/roles/" + roleCode,
                    "{\"roleCode\":\"AA_RENAMED\",\"roleName\":\"Maker\"}", adminToken).statusCode())
                    .isEqualTo(400);
            assertThat(request("PUT", "/api/sys/roles/AA_MISSING",
                    "{\"roleName\":\"Nope\"}", adminToken).statusCode()).isEqualTo(404);

            // A role that is still assigned cannot be deleted.
            HttpResponse<String> user = request("POST", "/api/sys/users",
                    userJson(username, PASSWORD, List.of(roleCode)), adminToken);
            assertThat(user.statusCode()).as(user.body()).isEqualTo(201);

            HttpResponse<String> listed = request("GET", "/api/sys/roles", null, adminToken);
            assertThat(listed.statusCode()).isEqualTo(200);
            List<Map<String, Object>> roles = JsonPath.read(listed.body(), "$");
            Map<String, Object> maker = roles.stream()
                    .filter(r -> roleCode.equals(r.get("roleCode"))).findFirst().orElseThrow();
            assertThat(((Number) maker.get("userCount")).longValue()).isEqualTo(1);

            HttpResponse<String> assigned = request("DELETE", "/api/sys/roles/" + roleCode, null, adminToken);
            assertThat(assigned.statusCode()).isEqualTo(409);
            assertThat((String) JsonPath.read(assigned.body(), "$.detail")).contains("still assigned");

            // The built-in SUPER_ADMIN role can never be deleted.
            HttpResponse<String> builtIn = request("DELETE", "/api/sys/roles/SUPER_ADMIN", null, adminToken);
            assertThat(builtIn.statusCode()).isEqualTo(409);
            assertThat((String) JsonPath.read(builtIn.body(), "$.detail")).contains("SUPER_ADMIN");

            assertThat(request("DELETE", "/api/sys/roles/AA_MISSING", null, adminToken).statusCode())
                    .isEqualTo(404);
        } finally {
            jdbcTemplate.update("delete from _sys_users where username = ?", username);
            jdbcTemplate.update("delete from _sys_roles where role_code in (?, 'AA_NONAME')", roleCode);
        }
    }

    @Test
    void userLifecycleAssignsRolesResetsPasswordAndTogglesActiveImmediately() throws Exception {
        String adminToken = adminToken();
        String makerRole = "AA_USER_MAKER";
        String viewerRole = "AA_USER_VIEWER";
        String username = "aa_ada";
        UUID userId = null;
        try {
            assertThat(request("POST", "/api/sys/roles",
                    "{\"roleCode\":\"" + makerRole + "\",\"roleName\":\"Maker\"}", adminToken).statusCode())
                    .isEqualTo(201);
            assertThat(request("POST", "/api/sys/roles",
                    "{\"roleCode\":\"" + viewerRole + "\",\"roleName\":\"Viewer\"}", adminToken).statusCode())
                    .isEqualTo(201);

            // Validation errors come back together as a 400 with an errors array.
            HttpResponse<String> invalid = request("POST", "/api/sys/users",
                    "{\"username\":\"!!\",\"password\":\"short\",\"email\":\"not-an-email\",\"roles\":[\"AA_NOPE\"]}",
                    adminToken);
            assertThat(invalid.statusCode()).isEqualTo(400);
            List<String> errors = JsonPath.read(invalid.body(), "$.errors");
            assertThat(errors).hasSizeGreaterThanOrEqualTo(4);

            HttpResponse<String> created = request("POST", "/api/sys/users",
                    """
                    {"username":"%s","password":"%s","fullName":"Ada Lovelace","email":"ada@example.test","roles":["%s"]}
                    """.formatted(username, PASSWORD, makerRole), adminToken);
            assertThat(created.statusCode()).as(created.body()).isEqualTo(201);
            userId = UUID.fromString(JsonPath.read(created.body(), "$.id"));
            assertThat((String) JsonPath.read(created.body(), "$.username")).isEqualTo(username);
            assertThat((String) JsonPath.read(created.body(), "$.fullName")).isEqualTo("Ada Lovelace");
            assertThat((Boolean) JsonPath.read(created.body(), "$.active")).isTrue();
            assertThat((List<String>) JsonPath.read(created.body(), "$.roles")).containsExactly(makerRole);
            assertThat(created.body()).doesNotContain("password").doesNotContain("passwordHash");
            assertThat(created.headers().firstValue("Location").orElse("")).endsWith("/api/sys/users/" + userId);

            HttpResponse<String> duplicate = request("POST", "/api/sys/users",
                    userJson(username, PASSWORD, List.of()), adminToken);
            assertThat(duplicate.statusCode()).isEqualTo(409);

            HttpResponse<String> missing = request("GET", "/api/sys/users/" + UUID.randomUUID(), null, adminToken);
            assertThat(missing.statusCode()).isEqualTo(404);

            // The new user can sign in and is not an administrator.
            HttpResponse<String> firstLogin = login(username, PASSWORD);
            assertThat(firstLogin.statusCode()).as(firstLogin.body()).isEqualTo(200);
            assertThat((Boolean) JsonPath.read(firstLogin.body(), "$.user.superAdmin")).isFalse();
            assertThat((List<String>) JsonPath.read(firstLogin.body(), "$.user.roles")).containsExactly(makerRole);
            String firstToken = JsonPath.read(firstLogin.body(), "$.token");

            // Update details and assign a second role.
            HttpResponse<String> updated = request("PUT", "/api/sys/users/" + userId, """
                    {"fullName":"Ada Byron","email":"","roles":["%s","%s"]}
                    """.formatted(viewerRole, makerRole), adminToken);
            assertThat(updated.statusCode()).as(updated.body()).isEqualTo(200);
            assertThat((String) JsonPath.read(updated.body(), "$.fullName")).isEqualTo("Ada Byron");
            assertThat((Object) JsonPath.read(updated.body(), "$.email")).isNull();
            assertThat((List<String>) JsonPath.read(updated.body(), "$.roles"))
                    .containsExactlyInAnyOrder(makerRole, viewerRole);

            HttpResponse<String> unknownRole = request("PUT", "/api/sys/users/" + userId,
                    "{\"roles\":[\"AA_NOT_A_ROLE\"]}", adminToken);
            assertThat(unknownRole.statusCode()).isEqualTo(400);
            assertThat((List<String>) JsonPath.read(unknownRole.body(), "$.errors"))
                    .anyMatch(message -> message.contains("AA_NOT_A_ROLE"));
            assertThat(request("PUT", "/api/sys/users/" + UUID.randomUUID(),
                    "{\"fullName\":\"Ghost\"}", adminToken).statusCode()).isEqualTo(404);

            // Deactivating applies immediately to existing tokens and new logins; reactivating restores both.
            HttpResponse<String> deactivated = request("PATCH", "/api/sys/users/" + userId + "/status",
                    "{\"active\":false}", adminToken);
            assertThat(deactivated.statusCode()).as(deactivated.body()).isEqualTo(200);
            assertThat((Boolean) JsonPath.read(deactivated.body(), "$.active")).isFalse();
            assertThat(login(username, PASSWORD).statusCode()).isEqualTo(401);
            assertThat(request("GET", "/api/auth/me", null, firstToken).statusCode()).isEqualTo(401);

            assertThat(request("PATCH", "/api/sys/users/" + userId + "/status", "{}", adminToken).statusCode())
                    .isEqualTo(400);
            assertThat(request("PATCH", "/api/sys/users/" + UUID.randomUUID() + "/status",
                    "{\"active\":false}", adminToken).statusCode()).isEqualTo(404);

            HttpResponse<String> reactivated = request("PATCH", "/api/sys/users/" + userId + "/status",
                    "{\"active\":true}", adminToken);
            assertThat(reactivated.statusCode()).isEqualTo(200);
            assertThat((Boolean) JsonPath.read(reactivated.body(), "$.active")).isTrue();

            HttpResponse<String> secondLogin = login(username, PASSWORD);
            assertThat(secondLogin.statusCode()).as(secondLogin.body()).isEqualTo(200);
            String liveToken = JsonPath.read(secondLogin.body(), "$.token");

            // Deactivate again: the live token stops working on the next request.
            assertThat(request("PATCH", "/api/sys/users/" + userId + "/status",
                    "{\"active\":false}", adminToken).statusCode()).isEqualTo(200);
            assertThat(request("GET", "/api/auth/me", null, liveToken).statusCode()).isEqualTo(401);
            assertThat(request("PATCH", "/api/sys/users/" + userId + "/status",
                    "{\"active\":true}", adminToken).statusCode()).isEqualTo(200);

            // Password reset invalidates the old password immediately.
            HttpResponse<String> tooShort = request("POST", "/api/sys/users/" + userId + "/reset-password",
                    "{\"password\":\"short\"}", adminToken);
            assertThat(tooShort.statusCode()).isEqualTo(400);
            assertThat(request("POST", "/api/sys/users/" + UUID.randomUUID() + "/reset-password",
                    "{\"password\":\"AnotherPass1!\"}", adminToken).statusCode()).isEqualTo(404);

            HttpResponse<String> reset = request("POST", "/api/sys/users/" + userId + "/reset-password",
                    "{\"password\":\"AnotherPass1!\"}", adminToken);
            assertThat(reset.statusCode()).isEqualTo(204);
            assertThat(login(username, PASSWORD).statusCode()).isEqualTo(401);
            assertThat(login(username, "AnotherPass1!").statusCode()).isEqualTo(200);

            // Changing active through the general update endpoint follows the same rules.
            HttpResponse<String> viaUpdate = request("PUT", "/api/sys/users/" + userId,
                    "{\"active\":false}", adminToken);
            assertThat(viaUpdate.statusCode()).isEqualTo(200);
            assertThat((Boolean) JsonPath.read(viaUpdate.body(), "$.active")).isFalse();
            assertThat(login(username, "AnotherPass1!").statusCode()).isEqualTo(401);

            // Delete removes the account and its role links together.
            HttpResponse<String> deleted = request("DELETE", "/api/sys/users/" + userId, null, adminToken);
            assertThat(deleted.statusCode()).isEqualTo(204);
            assertThat(request("GET", "/api/sys/users/" + userId, null, adminToken).statusCode()).isEqualTo(404);
            assertThat(request("DELETE", "/api/sys/users/" + userId, null, adminToken).statusCode()).isEqualTo(404);
            assertThat(jdbcTemplate.queryForObject(
                    "select count(*) from _sys_user_roles where user_id = ?", Long.class, userId)).isZero();
            userId = null;
            assertThat(login(username, "AnotherPass1!").statusCode()).isEqualTo(401);

            // With the user gone the role is unassigned and can be deleted.
            assertThat(request("DELETE", "/api/sys/roles/" + makerRole, null, adminToken).statusCode())
                    .isEqualTo(204);
        } finally {
            jdbcTemplate.update("delete from _sys_users where username = ?", username);
            jdbcTemplate.update("delete from _sys_roles where role_code in (?, ?)", makerRole, viewerRole);
        }
    }

    @Test
    void permissionMatrixSavesDirectlyAndAppliesToExistingTokens() throws Exception {
        String adminToken = adminToken();
        String moduleName = "aa_perm_items";
        String roleCode = "AA_PERM_VIEWER";
        String username = "aa_perm_user";
        String tableName = "app_" + moduleName;
        try {
            HttpResponse<String> module = request("POST", "/api/sys/modules", """
                    {
                      "moduleName": "%s",
                      "label": "Perm Items",
                      "softDelete": false,
                      "fields": [
                        {"name": "name", "label": "Name", "type": "string", "required": true, "maxLength": 80}
                      ]
                    }
                    """.formatted(moduleName), adminToken);
            assertThat(module.statusCode()).as(module.body()).isEqualTo(201);
            assertThat(request("POST", "/api/sys/roles",
                    "{\"roleCode\":\"" + roleCode + "\",\"roleName\":\"Perm Viewer\"}", adminToken).statusCode())
                    .isEqualTo(201);
            HttpResponse<String> createdUser = request("POST", "/api/sys/users",
                    userJson(username, PASSWORD, List.of(roleCode)), adminToken);
            assertThat(createdUser.statusCode()).as(createdUser.body()).isEqualTo(201);
            String userToken = JsonPath.read(login(username, PASSWORD).body(), "$.token");

            // Without grants the module is invisible and unreadable.
            assertThat(request("GET", "/api/data/" + moduleName, null, userToken).statusCode()).isEqualTo(403);

            HttpResponse<String> matrix = request("GET", "/api/sys/permissions", null, adminToken);
            assertThat(matrix.statusCode()).as(matrix.body()).isEqualTo(200);
            List<String> roleCodes = JsonPath.read(matrix.body(), "$.roles[*].roleCode");
            assertThat(roleCodes).contains("SUPER_ADMIN", roleCode);
            List<String> moduleNames = JsonPath.read(matrix.body(), "$.modules[*].moduleName");
            assertThat(moduleNames).contains(moduleName);
            assertThat((Boolean) JsonPath.read(matrix.body(),
                    "$.grants." + roleCode + "." + moduleName + ".canRead")).isFalse();
            assertThat((Boolean) JsonPath.read(matrix.body(),
                    "$.grants." + roleCode + "." + moduleName + ".canCreate")).isFalse();

            // Grant READ only.
            HttpResponse<String> readOnly = request("PUT", "/api/sys/permissions/" + roleCode, """
                    {"grants":{"%s":{"canCreate":false,"canRead":true,"canUpdate":false,"canDelete":false}}}
                    """.formatted(moduleName), adminToken);
            assertThat(readOnly.statusCode()).as(readOnly.body()).isEqualTo(200);
            assertThat((String) JsonPath.read(readOnly.body(), "$.roleCode")).isEqualTo(roleCode);
            assertThat((Boolean) JsonPath.read(readOnly.body(), "$.grants." + moduleName + ".canRead")).isTrue();
            assertThat((Boolean) JsonPath.read(readOnly.body(), "$.grants." + moduleName + ".canCreate")).isFalse();

            // Existing token sees the grant immediately.
            HttpResponse<String> list = request("GET", "/api/data/" + moduleName, null, userToken);
            assertThat(list.statusCode()).as(list.body()).isEqualTo(200);
            assertThat(request("POST", "/api/data/" + moduleName, "{\"name\":\"Nope\"}", userToken)
                    .statusCode()).isEqualTo(403);

            // Full CRUD grant.
            HttpResponse<String> full = request("PUT", "/api/sys/permissions/" + roleCode, """
                    {"grants":{"%s":{"canCreate":true,"canRead":true,"canUpdate":true,"canDelete":true}}}
                    """.formatted(moduleName), adminToken);
            assertThat(full.statusCode()).isEqualTo(200);
            HttpResponse<String> createdRecord = request("POST", "/api/data/" + moduleName,
                    "{\"name\":\"Perm record\"}", userToken);
            assertThat(createdRecord.statusCode()).as(createdRecord.body()).isEqualTo(201);
            long recordId = ((Number) JsonPath.read(createdRecord.body(), "$.id")).longValue();
            assertThat(request("PUT", "/api/data/" + moduleName + "/" + recordId,
                    "{\"name\":\"Perm updated\"}", userToken).statusCode()).isEqualTo(200);
            assertThat(request("DELETE", "/api/data/" + moduleName + "/" + recordId, null, userToken)
                    .statusCode()).isEqualTo(204);

            HttpResponse<String> me = request("GET", "/api/auth/me", null, userToken);
            assertThat((Boolean) JsonPath.read(me.body(), "$.permissions." + moduleName + ".canDelete")).isTrue();

            // All-false grants delete the row from _sys_module_permissions.
            HttpResponse<String> cleared = request("PUT", "/api/sys/permissions/" + roleCode, """
                    {"grants":{"%s":{"canCreate":false,"canRead":false,"canUpdate":false,"canDelete":false}}}
                    """.formatted(moduleName), adminToken);
            assertThat(cleared.statusCode()).as(cleared.body()).isEqualTo(200);
            assertThat((Map<String, Object>) JsonPath.read(cleared.body(), "$.grants")).isEmpty();
            assertThat(jdbcTemplate.queryForObject("""
                    select count(*) from _sys_module_permissions where role_code = ? and module_name = ?
                    """, Long.class, roleCode, moduleName)).isZero();
            assertThat(request("GET", "/api/data/" + moduleName, null, userToken).statusCode()).isEqualTo(403);

            // Validation: unknown module, unknown role, malformed body and the built-in role.
            HttpResponse<String> unknownModule = request("PUT", "/api/sys/permissions/" + roleCode,
                    "{\"grants\":{\"no_such_module\":{\"canRead\":true}}}", adminToken);
            assertThat(unknownModule.statusCode()).isEqualTo(400);
            assertThat((List<String>) JsonPath.read(unknownModule.body(), "$.errors"))
                    .anyMatch(message -> message.contains("no_such_module"));

            assertThat(request("PUT", "/api/sys/permissions/AA_NO_ROLE", "{\"grants\":{}}", adminToken)
                    .statusCode()).isEqualTo(404);
            HttpResponse<String> missingGrants = request("PUT", "/api/sys/permissions/" + roleCode,
                    "{}", adminToken);
            assertThat(missingGrants.statusCode()).isEqualTo(400);
            assertThat((List<String>) JsonPath.read(missingGrants.body(), "$.errors")).isNotEmpty();
            assertThat(request("PUT", "/api/sys/permissions/" + roleCode, "{bad json", adminToken)
                    .statusCode()).isEqualTo(400);
            HttpResponse<String> builtIn = request("PUT", "/api/sys/permissions/SUPER_ADMIN",
                    "{\"grants\":{}}", adminToken);
            assertThat(builtIn.statusCode()).isEqualTo(409);
            assertThat((String) JsonPath.read(builtIn.body(), "$.detail")).contains("SUPER_ADMIN");

            // A failed save leaves the previously saved grants untouched.
            assertThat(request("PUT", "/api/sys/permissions/" + roleCode, """
                    {"grants":{"%s":{"canRead":true}}}
                    """.formatted(moduleName), adminToken).statusCode()).isEqualTo(200);
            assertThat(request("PUT", "/api/sys/permissions/" + roleCode, """
                    {"grants":{"%s":{"canRead":true},"no_such_module":{"canRead":true}}}
                    """.formatted(moduleName), adminToken).statusCode()).isEqualTo(400);
            assertThat(request("GET", "/api/data/" + moduleName, null, userToken).statusCode()).isEqualTo(200);

            HttpResponse<String> refreshed = request("GET", "/api/sys/permissions", null, adminToken);
            assertThat((Boolean) JsonPath.read(refreshed.body(),
                    "$.grants." + roleCode + "." + moduleName + ".canRead")).isTrue();
        } finally {
            jdbcTemplate.execute("drop table if exists " + tableName);
            jdbcTemplate.update("delete from _sys_modules where module_key = ?", moduleName);
            jdbcTemplate.update("delete from _sys_users where username = ?", username);
            jdbcTemplate.update("delete from _sys_roles where role_code = ?", roleCode);
        }
    }

    @Test
    void administratorsCannotLockThemselvesOut() throws Exception {
        String adminToken = adminToken();
        HttpResponse<String> me = request("GET", "/api/auth/me", null, adminToken);
        String adminId = JsonPath.read(me.body(), "$.id");
        String adminUsername = JsonPath.read(me.body(), "$.username");
        String originalFullName = JsonPath.read(me.body(), "$.fullName");
        String originalEmail = JsonPath.read(me.body(), "$.email");

        HttpResponse<String> deactivateSelf = request("PATCH", "/api/sys/users/" + adminId + "/status",
                "{\"active\":false}", adminToken);
        assertThat(deactivateSelf.statusCode()).isEqualTo(409);
        assertThat((String) JsonPath.read(deactivateSelf.body(), "$.detail"))
                .contains("cannot deactivate your own account");

        HttpResponse<String> updateDeactivate = request("PUT", "/api/sys/users/" + adminId,
                "{\"active\":false}", adminToken);
        assertThat(updateDeactivate.statusCode()).isEqualTo(409);

        HttpResponse<String> removeOwnRole = request("PUT", "/api/sys/users/" + adminId,
                "{\"roles\":[]}", adminToken);
        assertThat(removeOwnRole.statusCode()).isEqualTo(409);
        assertThat((String) JsonPath.read(removeOwnRole.body(), "$.detail"))
                .contains("cannot remove the SUPER_ADMIN role");

        HttpResponse<String> deleteSelf = request("DELETE", "/api/sys/users/" + adminId, null, adminToken);
        assertThat(deleteSelf.statusCode()).isEqualTo(409);
        assertThat((String) JsonPath.read(deleteSelf.body(), "$.detail"))
                .contains("cannot delete your own account");

        // A harmless self-update with the SUPER_ADMIN role kept still works.
        HttpResponse<String> safeUpdate = request("PUT", "/api/sys/users/" + adminId, """
                {"fullName":"%s","email":"%s","active":true,"roles":["SUPER_ADMIN"]}
                """.formatted(originalFullName, originalEmail), adminToken);
        assertThat(safeUpdate.statusCode()).as(safeUpdate.body()).isEqualTo(200);
        assertThat((String) JsonPath.read(safeUpdate.body(), "$.username")).isEqualTo(adminUsername);
        assertThat((Boolean) JsonPath.read(safeUpdate.body(), "$.active")).isTrue();

        // The default administrator remains able to sign in afterwards.
        assertThat(login("admin", "admin123").statusCode()).isEqualTo(200);
        assertThat(jdbcTemplate.queryForObject("""
                select count(*) from _sys_users where username = 'admin' and active = true
                """, Long.class)).isEqualTo(1);
    }

    private String userJson(String username, String password, List<String> roles) throws Exception {
        return mapper.writeValueAsString(Map.of(
                "username", username,
                "password", password,
                "fullName", "Test User",
                "email", username + "@example.test",
                "roles", roles));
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
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(baseUrl + path))
                .timeout(Duration.ofSeconds(20));
        if (token != null) {
            builder.header("Authorization", "Bearer " + token);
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
