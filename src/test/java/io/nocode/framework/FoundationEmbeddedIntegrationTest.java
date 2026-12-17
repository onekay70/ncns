package io.nocode.framework;

import static org.assertj.core.api.Assertions.assertThat;

import com.jayway.jsonpath.JsonPath;
import io.nocode.framework.config.DatabaseDescriptor;
import io.nocode.framework.config.SysSchemaInitializer;
import io.nocode.framework.testsupport.TestAuth;
import org.springframework.security.crypto.password.PasswordEncoder;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.sql.Timestamp;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.annotation.Transactional;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class FoundationEmbeddedIntegrationTest {

    private static final Path DATA_DIRECTORY =
            Path.of("target/test-data/embedded-" + UUID.randomUUID()).toAbsolutePath();

    @DynamicPropertySource
    static void configure(DynamicPropertyRegistry registry) {
        registry.add("spring.boot.admin.client.enabled", () -> "false");
        registry.add("spring.thymeleaf.check-template-location", () -> "false");
        registry.add("app.database.embedded.data-dir", DATA_DIRECTORY::toString);
        registry.add("app.database.embedded.port", () -> "0");
    }

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private DatabaseDescriptor databaseDescriptor;

    @Autowired
    private SysSchemaInitializer schemaInitializer;

    @Autowired
    private Environment environment;

    @Autowired
    private PasswordEncoder passwordEncoder;

    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .build();

    @Test
    void embeddedPostgres18IsActive() {
        assertThat(databaseDescriptor.mode()).isEqualTo(DatabaseDescriptor.Mode.EMBEDDED);

        String serverVersion = jdbcTemplate.queryForObject(
                "select current_setting('server_version')", String.class);
        Integer major = jdbcTemplate.queryForObject(
                "select current_setting('server_version_num')::integer / 10000", Integer.class);

        assertThat(major).isEqualTo(18);
        assertThat(serverVersion).startsWith("18.");
    }

    @Test
    void allFourMetadataTablesExist() {
        List<String> expected = List.of("_sys_modules", "_sys_fields", "_sys_relations", "_sys_workflows", "_sys_audit_logs");

        for (String table : expected) {
            String resolved = jdbcTemplate.queryForObject("select to_regclass(?)::text", String.class, table);
            assertThat(resolved).as("table %s", table).isEqualTo(table);
        }
    }

    @Test
    void authAndRbacTablesExistAndDefaultAdminIsSeeded() {
        List<String> expected = List.of(
                "_sys_users", "_sys_roles", "_sys_user_roles", "_sys_module_permissions");
        for (String table : expected) {
            String resolved = jdbcTemplate.queryForObject("select to_regclass(?)::text", String.class, table);
            assertThat(resolved).as("table %s", table).isEqualTo(table);
        }

        String hash = jdbcTemplate.queryForObject(
                "select password_hash from _sys_users where username = 'admin'", String.class);
        assertThat(hash).startsWith("$2").doesNotContain("admin123");
        assertThat(passwordEncoder.matches("admin123", hash)).isTrue();

        List<String> roles = jdbcTemplate.queryForList("""
                select r.role_code
                from _sys_roles r
                join _sys_user_roles ur on ur.role_id = r.id
                join _sys_users u on u.id = ur.user_id
                where u.username = 'admin'
                """, String.class);
        assertThat(roles).containsExactly("SUPER_ADMIN");
    }

    @Test
    void schemaScriptCanRunAgainWithoutErrors() {
        schemaInitializer.afterPropertiesSet();

        Integer tableCount = jdbcTemplate.queryForObject("""
                select count(*)
                from pg_class
                where relkind = 'r'
                  and relname in ('_sys_modules', '_sys_fields', '_sys_relations', '_sys_workflows', '_sys_audit_logs')
                """, Integer.class);
        assertThat(tableCount).isEqualTo(5);
    }

    @Test
    @Transactional
    void metadataDefaultsUseUuidV7AndUpdatedAtTrigger() {
        UUID moduleId = jdbcTemplate.queryForObject("""
                insert into _sys_modules (module_key, display_name, table_name)
                values ('test_customers', 'Test Customers', 'test_customers')
                returning id
                """, UUID.class);

        String uuidText = jdbcTemplate.queryForObject(
                "select id::text from _sys_modules where id = ?", String.class, moduleId);
        Timestamp beforeUpdate = jdbcTemplate.queryForObject(
                "select updated_at from _sys_modules where id = ?", Timestamp.class, moduleId);

        assertThat(moduleId).isNotNull();
        assertThat(uuidText.substring(14, 15)).as("UUID version nibble").isEqualTo("7");

        jdbcTemplate.update("update _sys_modules set display_name = 'Customers' where id = ?", moduleId);
        Timestamp afterUpdate = jdbcTemplate.queryForObject(
                "select updated_at from _sys_modules where id = ?", Timestamp.class, moduleId);

        assertThat(afterUpdate).isAfterOrEqualTo(beforeUpdate);
        assertThat(jdbcTemplate.queryForObject(
                "select display_name from _sys_modules where id = ?", String.class, moduleId))
                .isEqualTo("Customers");
    }

    @Test
    void schemaEnforcesRelationAndManyToManyRules() {
        UUID sourceId = insertModule("test_orders", "test_orders");
        UUID targetId = insertModule("test_products", "test_products");
        try {
            org.assertj.core.api.Assertions.assertThatThrownBy(() -> jdbcTemplate.update("""
                    insert into _sys_relations (relation_key, display_name, source_module_id, target_module_id, relation_type)
                    values ('order_products', 'Order products', ?, ?, 'many_to_many')
                    """, sourceId, targetId))
                    .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);

            jdbcTemplate.update("""
                    insert into _sys_relations
                        (relation_key, display_name, source_module_id, target_module_id, relation_type, join_table_name)
                    values ('order_products', 'Order products', ?, ?, 'many_to_many', 'test_order_products')
                    """, sourceId, targetId);

            Integer relations = jdbcTemplate.queryForObject(
                    "select count(*) from _sys_relations where relation_key = 'order_products'", Integer.class);
            assertThat(relations).isEqualTo(1);
        } finally {
            jdbcTemplate.update("delete from _sys_relations where source_module_id in (?, ?)", sourceId, targetId);
            jdbcTemplate.update("delete from _sys_modules where id in (?, ?)", sourceId, targetId);
        }
    }

    @Test
    void statusApiReportsThePinnedStackAndEmbeddedDatabase() throws Exception {
        HttpResponse<String> response = getWithToken("/api/system/status", adminToken());

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.headers().firstValue("content-type").orElse("")).contains("application/json");
        assertThat((String) JsonPath.read(response.body(), "$.database.mode")).isEqualTo("EMBEDDED");
        assertThat((Integer) JsonPath.read(response.body(), "$.database.serverMajorVersion")).isEqualTo(18);
        assertThat((String) JsonPath.read(response.body(), "$.database.embeddedDataDirectory"))
                .isEqualTo(DATA_DIRECTORY.toString());
        assertThat((String) JsonPath.read(response.body(), "$.database.jdbcUrl"))
                .startsWith("jdbc:postgresql://127.0.0.1:");

        assertThat((String) JsonPath.read(response.body(), "$.runtime.java")).isEqualTo("27.0.1.1");
        assertThat((String) JsonPath.read(response.body(), "$.runtime.springBoot")).isEqualTo("4.2.0");
        assertThat((String) JsonPath.read(response.body(), "$.runtime.tomcat")).isEqualTo("11.0.30");
        assertThat((String) JsonPath.read(response.body(), "$.runtime.springBootAdmin")).isEqualTo("4.2.0");
        assertThat((String) JsonPath.read(response.body(), "$.runtime.bootstrap")).isEqualTo("5.3.9");
        assertThat((String) JsonPath.read(response.body(), "$.runtime.jquery")).isEqualTo("4.1.0");

        assertThat((Integer) JsonPath.read(response.body(), "$.metadata.tableCount")).isEqualTo(5);
        List<String> tableNames = JsonPath.read(response.body(), "$.metadata.tables[*].name");
        assertThat(tableNames).containsExactly(
                "_sys_modules", "_sys_fields", "_sys_relations", "_sys_workflows", "_sys_audit_logs");
    }

    @Test
    void offlineFrontendAssetsAndAdminUiAreServed() throws Exception {
        HttpResponse<String> index = get("/");
        assertThat(index.statusCode()).isEqualTo(200);
        assertThat(index.body())
                .contains("/vendor/bootstrap/bootstrap.min.css")
                .contains("/vendor/jquery/jquery.min.js")
                .doesNotContain("https://cdn.");

        HttpResponse<String> bootstrapCss = get("/vendor/bootstrap/bootstrap.min.css");
        assertThat(bootstrapCss.statusCode()).isEqualTo(200);
        assertThat(bootstrapCss.body()).contains("Bootstrap  v5.3.9");

        HttpResponse<String> jquery = get("/vendor/jquery/jquery.min.js");
        assertThat(jquery.statusCode()).isEqualTo(200);
        assertThat(jquery.body()).contains("jQuery v4.1.0");

        assertThat(get("/index.html").statusCode()).isEqualTo(200);
        HttpResponse<String> appJs = get("/app.js");
        assertThat(appJs.statusCode()).isEqualTo(200);
        assertThat(appJs.body()).contains("NoCode Workspace UI");
        assertThat(get("/js/app.js").statusCode()).isEqualTo(200);

        HttpResponse<String> admin = get("/admin");
        assertThat(admin.statusCode()).isEqualTo(200);
        assertThat(admin.body()).contains("NoCode Framework Admin");
    }

    @Test
    void waitingRoomIsDisabledByDefaultAndReportsStatus() throws Exception {
        HttpResponse<String> status = get("/api/queue/status");

        assertThat(status.statusCode()).isEqualTo(200);
        assertThat(status.headers().firstValue("content-type").orElse("")).contains("application/json");
        assertThat(status.headers().firstValue("cache-control").orElse("")).contains("no-store");
        assertThat(status.headers().firstValue("set-cookie")).isEmpty();
        assertThat((Boolean) JsonPath.read(status.body(), "$.enabled")).isFalse();
        assertThat((Boolean) JsonPath.read(status.body(), "$.admitted")).isTrue();
        assertThat((String) JsonPath.read(status.body(), "$.status")).isEqualTo("DISABLED");
        assertThat((Integer) JsonPath.read(status.body(), "$.maxActiveUsers")).isEqualTo(200);
        assertThat((Integer) JsonPath.read(status.body(), "$.sessionTimeoutSeconds")).isEqualTo(600);

        // With the queue off, gated APIs behave normally (401 without a JWT, not 429).
        assertThat(get("/api/auth/me").statusCode()).isEqualTo(401);

        // The waiting room assets are public regardless of the toggle.
        HttpResponse<String> queuePage = get("/queue.html");
        assertThat(queuePage.statusCode()).isEqualTo(200);
        assertThat(queuePage.body()).contains("/vendor/bootstrap/bootstrap.min.css").contains("/js/queue.js");
        assertThat(get("/js/queue.js").statusCode()).isEqualTo(200);
    }

    private UUID insertModule(String moduleKey, String tableName) {
        return jdbcTemplate.queryForObject("""
                insert into _sys_modules (module_key, display_name, table_name)
                values (?, ?, ?)
                returning id
                """, UUID.class, moduleKey, moduleKey.replace('_', ' '), tableName);
    }

    private String adminToken() throws Exception {
        return TestAuth.adminToken(baseUrl(), http);
    }

    private String baseUrl() {
        int port = Integer.parseInt(environment.getRequiredProperty("local.server.port"));
        return "http://127.0.0.1:" + port;
    }

    private HttpResponse<String> get(String path) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create(baseUrl() + path))
                .timeout(Duration.ofSeconds(10))
                .GET()
                .build();
        return http.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> getWithToken(String path, String token) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create(baseUrl() + path))
                .timeout(Duration.ofSeconds(10))
                .header("Authorization", "Bearer " + token)
                .GET()
                .build();
        return http.send(request, HttpResponse.BodyHandlers.ofString());
    }
}
