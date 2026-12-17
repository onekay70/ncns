package io.nocode.framework;

import static org.assertj.core.api.Assertions.assertThat;

import com.jayway.jsonpath.JsonPath;
import io.nocode.framework.config.DatabaseDescriptor;
import io.nocode.framework.testsupport.TestAuth;
import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * Starts an independently managed PostgreSQL 18 server and supplies it through
 * DB_URL / DB_USERNAME / DB_PASSWORD-equivalent properties. The application must
 * connect to it as an external database and must not start its own embedded instance.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ExternalDatabaseIntegrationTest {

    private static EmbeddedPostgres externalPostgres;

    private static String externalJdbcUrl;

    @DynamicPropertySource
    static void registerExternalDatabase(DynamicPropertyRegistry registry) {
        try {
            Path dataDirectory = Path.of("target/test-data/external-" + UUID.randomUUID()).toAbsolutePath();
            externalPostgres = EmbeddedPostgres.builder()
                    .setDataDirectory(dataDirectory)
                    .setCleanDataDirectory(false)
                    .setRegisterShutdownHook(false)
                    .setPort(0)
                    .setServerConfig("listen_addresses", "127.0.0.1")
                    .start();
        } catch (IOException ex) {
            throw new UncheckedIOException("Could not start the external test PostgreSQL", ex);
        }
        externalJdbcUrl = "jdbc:postgresql://127.0.0.1:" + externalPostgres.getPort() + "/postgres";

        registry.add("spring.boot.admin.client.enabled", () -> "false");
        registry.add("spring.thymeleaf.check-template-location", () -> "false");
        registry.add("app.database.url", () -> externalJdbcUrl);
        registry.add("app.database.username", () -> "postgres");
        registry.add("app.database.password", () -> "postgres");
        // External mode requires a strong, non-default JWT signing secret.
        registry.add("app.security.jwt.secret", () -> "external-database-test-secret-0123456789abcdef");
        // A poisoned embedded setting proves external mode never touches the embedded data directory.
        registry.add("app.database.embedded.data-dir", () -> "/path/that/must/not/be/created");
    }

    @AfterAll
    static void stopExternalDatabase() throws IOException {
        if (externalPostgres != null) {
            externalPostgres.close();
        }
    }

    @Autowired
    private DatabaseDescriptor databaseDescriptor;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private Environment environment;

    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .build();

    @Test
    void connectsToExternalPostgresql18WithoutEmbeddedStartup() {
        assertThat(databaseDescriptor.mode()).isEqualTo(DatabaseDescriptor.Mode.EXTERNAL);
        assertThat(databaseDescriptor.safeJdbcUrl()).isEqualTo(externalJdbcUrl);
        assertThat(databaseDescriptor.embeddedDataDirectory()).isNull();
        assertThat(Path.of("/path/that/must/not/be/created")).doesNotExist();

        Integer major = jdbcTemplate.queryForObject(
                "select current_setting('server_version_num')::integer / 10000", Integer.class);
        Integer port = jdbcTemplate.queryForObject("select inet_server_port()", Integer.class);
        assertThat(major).isEqualTo(18);
        assertThat(port).isEqualTo(externalPostgres.getPort());
    }

    @Test
    void coreMetadataSchemaIsInitializedOnTheExternalServer() {
        Integer tableCount = jdbcTemplate.queryForObject("""
                select count(*)
                from pg_class
                where relkind = 'r'
                  and relname in ('_sys_modules', '_sys_fields', '_sys_relations', '_sys_workflows', '_sys_audit_logs')
                """, Integer.class);
        assertThat(tableCount).isEqualTo(5);
    }

    @Test
    void statusApiReportsExternalModeWithoutCredentials() throws Exception {
        String token = TestAuth.adminToken("http://127.0.0.1:" + environment.getRequiredProperty("local.server.port"), http);
        HttpResponse<String> response = get("/api/system/status", token);

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat((String) JsonPath.read(response.body(), "$.database.mode")).isEqualTo("EXTERNAL");
        assertThat((String) JsonPath.read(response.body(), "$.database.jdbcUrl")).isEqualTo(externalJdbcUrl);
        assertThat(response.body()).doesNotContain("password", "postgres:postgres");
        assertThat((Object) JsonPath.read(response.body(), "$.database.embeddedDataDirectory")).isNull();
        assertThat((Integer) JsonPath.read(response.body(), "$.metadata.tableCount")).isEqualTo(5);
    }

    private HttpResponse<String> get(String path, String token) throws Exception {
        int port = Integer.parseInt(environment.getRequiredProperty("local.server.port"));
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .timeout(Duration.ofSeconds(10))
                .header("Authorization", "Bearer " + token)
                .GET()
                .build();
        return http.send(request, HttpResponse.BodyHandlers.ofString());
    }
}
