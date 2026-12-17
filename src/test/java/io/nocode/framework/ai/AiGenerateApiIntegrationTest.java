package io.nocode.framework.ai;

import static org.assertj.core.api.Assertions.assertThat;

import com.jayway.jsonpath.JsonPath;
import io.nocode.framework.testsupport.TestAuth;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.env.Environment;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.ObjectMapper;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class AiGenerateApiIntegrationTest {

    private static final Path DATA_DIRECTORY =
            Path.of("target/test-data/ai-api-" + UUID.randomUUID()).toAbsolutePath();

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

    private String adminToken;

    @org.junit.jupiter.api.BeforeEach
    void authenticate() throws Exception {
        int port = Integer.parseInt(environment.getProperty("local.server.port"));
        adminToken = TestAuth.adminToken("http://127.0.0.1:" + port, http);
    }

    @Test
    void generatesDeployableBlueprintsInEnglishAndMalay() throws Exception {
        HttpResponse<String> english = post("/api/sys/ai-generate", """
                {"prompt": "Build a customer directory with name, email, phone, address and active status"}
                """);
        assertThat(english.statusCode()).isEqualTo(200);
        assertThat(contentType(english)).contains("application/json");
        assertThat((Boolean) JsonPath.read(english.body(), "$.simulated")).isTrue();
        assertThat((String) JsonPath.read(english.body(), "$.summary")).contains("generated locally");
        assertThat((String) JsonPath.read(english.body(), "$.blueprint.moduleName")).isEqualTo("pelanggan");
        List<String> englishFields = JsonPath.read(english.body(), "$.blueprint.fields[*].name");
        assertThat(englishFields).contains("code", "name", "email", "phone", "address", "active", "status");

        // The generated draft must deploy through the normal metadata API unchanged.
        Object blueprintNode = JsonPath.read(english.body(), "$.blueprint");
        String blueprintJson = new ObjectMapper().writeValueAsString(blueprintNode);
        HttpResponse<String> deploy = post("/api/sys/modules", blueprintJson);
        assertThat(deploy.statusCode()).as(deploy.body()).isEqualTo(201);
        assertThat((String) JsonPath.read(deploy.body(), "$.tableName")).isEqualTo("app_pelanggan");

        HttpResponse<String> record = post("/api/data/pelanggan", """
                {"code": "CUS-001", "name": "Acme Sdn Bhd", "email": "acme@example.com"}
                """);
        assertThat(record.statusCode()).as(record.body()).isEqualTo(201);
        assertThat((String) JsonPath.read(record.body(), "$.status")).isEqualTo("draft");
        assertThat((Boolean) JsonPath.read(record.body(), "$.active")).isTrue();

        HttpResponse<String> malay = post("/api/sys/ai-generate", """
                {"prompt": "Saya ingin buat aplikasi perbelanjaan untuk rekod tuntutan dengan nama, jumlah, kategori, catatan dan lampiran"}
                """);
        assertThat(malay.statusCode()).isEqualTo(200);
        assertThat((String) JsonPath.read(malay.body(), "$.blueprint.moduleName")).isEqualTo("perbelanjaan");
        List<String> malayFields = JsonPath.read(malay.body(), "$.blueprint.fields[*].name");
        assertThat(malayFields).contains("kod", "nama", "jumlah", "kategori", "catatan", "lampiran");

        HttpResponse<String> malayDeploy = post("/api/sys/modules",
                new ObjectMapper().writeValueAsString(JsonPath.read(malay.body(), "$.blueprint")));
        assertThat(malayDeploy.statusCode()).as(malayDeploy.body()).isEqualTo(201);
    }

    @Test
    void rejectsBlankPromptWithProblemDetail() throws Exception {
        HttpResponse<String> blank = post("/api/sys/ai-generate", """
                {"prompt": "   "}
                """);
        assertThat(blank.statusCode()).isEqualTo(400);
        assertThat(contentType(blank)).contains("application/problem+json");
        assertThat((String) JsonPath.read(blank.body(), "$.title")).isEqualTo("Invalid generation prompt");
        List<String> errors = JsonPath.read(blank.body(), "$.errors");
        assertThat(errors).anyMatch(error -> error.contains("prompt is required"));

        HttpResponse<String> missingBody = post("/api/sys/ai-generate", "{}");
        assertThat(missingBody.statusCode()).isEqualTo(400);
    }

    private HttpResponse<String> post(String path, String body) throws Exception {
        int port = Integer.parseInt(environment.getProperty("local.server.port"));
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .timeout(Duration.ofSeconds(20))
                .header("Content-Type", "application/json")
                .header("Authorization", "Bearer " + adminToken)
                .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
                .build();
        return http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    private static String contentType(HttpResponse<String> response) {
        return response.headers().firstValue("Content-Type").orElse("");
    }
}
