package io.nocode.framework.ai;

import static org.assertj.core.api.Assertions.assertThat;

import com.jayway.jsonpath.JsonPath;
import com.sun.net.httpserver.HttpServer;
import io.nocode.framework.testsupport.TestAuth;
import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.env.Environment;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.ObjectMapper;

/**
 * End-to-end test of {@code POST /api/sys/ai-generate} with {@code ai.api.url} pointed at a
 * local OpenAI-compatible stub server: the request shape, the system prompt, the single
 * retry, error mapping, and deploying the generated blueprint through the metadata API.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class AiGeneratorApiIntegrationTest {

    private static final Path DATA_DIRECTORY =
            Path.of("target/test-data/ai-generator-" + UUID.randomUUID()).toAbsolutePath();

    private static final Queue<StubReply> REPLIES = new ConcurrentLinkedQueue<>();

    private static final List<RecordedRequest> REQUESTS = Collections.synchronizedList(new ArrayList<>());

    private static final HttpServer STUB;

    static {
        try {
            STUB = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            STUB.createContext("/v1/chat/completions", exchange -> {
                String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                REQUESTS.add(new RecordedRequest(
                        exchange.getRequestMethod(),
                        exchange.getRequestHeaders().getFirst("Authorization"),
                        body));
                StubReply reply = REPLIES.poll();
                if (reply == null) {
                    reply = new StubReply(500, "{\"error\":{\"message\":\"stub queue is empty\"}}");
                }
                byte[] bytes = reply.body().getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(reply.status(), bytes.length);
                try (OutputStream out = exchange.getResponseBody()) {
                    out.write(bytes);
                }
            });
            STUB.start();
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }

    @DynamicPropertySource
    static void configure(DynamicPropertyRegistry registry) {
        registry.add("spring.boot.admin.client.enabled", () -> "false");
        registry.add("spring.thymeleaf.check-template-location", () -> "false");
        registry.add("app.database.embedded.data-dir", DATA_DIRECTORY::toString);
        registry.add("app.database.embedded.port", () -> "0");
        registry.add("ai.api.url", () -> "http://127.0.0.1:" + STUB.getAddress().getPort() + "/v1");
        registry.add("ai.api.key", () -> "test-key");
        registry.add("ai.api.model", () -> "stub-model");
    }

    @Autowired
    private Environment environment;

    private final ObjectMapper mapper = new ObjectMapper();

    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .build();

    private String adminToken;

    @BeforeEach
    void resetStub() throws Exception {
        REPLIES.clear();
        REQUESTS.clear();
        int port = Integer.parseInt(environment.getProperty("local.server.port"));
        adminToken = TestAuth.adminToken("http://127.0.0.1:" + port, http);
    }

    @AfterAll
    static void stopStub() {
        STUB.stop(0);
    }

    @Test
    void retriesOnceAfterMalformedJsonThenReturnsDeployableBlueprint() throws Exception {
        String prompt = "Bina aplikasi inventori dengan kod, nama, harga dan tarikh luput";
        REPLIES.add(new StubReply(200, chatEnvelope("```json\n{\"moduleName\": \"inventori\", \"fields\": [}\n```")));
        REPLIES.add(new StubReply(200, chatEnvelope(INVENTORI_BLUEPRINT)));

        HttpResponse<String> response = post("/api/sys/ai-generate", promptJson(prompt));

        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
        assertThat(contentType(response)).contains("application/json");
        assertThat((Boolean) JsonPath.read(response.body(), "$.simulated")).isFalse();
        assertThat((String) JsonPath.read(response.body(), "$.model")).isEqualTo("stub-model");
        assertThat((String) JsonPath.read(response.body(), "$.summary"))
                .contains("inventori").contains("4 field(s)").contains("generated by stub-model");
        assertThat((String) JsonPath.read(response.body(), "$.blueprint.moduleName")).isEqualTo("inventori");
        List<String> fields = JsonPath.read(response.body(), "$.blueprint.fields[*].name");
        assertThat(fields).containsExactly("kod", "nama", "harga", "tarikh_luput");

        // First call: strict system prompt + raw user prompt. Second call: the bad reply plus the
        // rejection reason, so the model can correct itself.
        assertThat(REQUESTS).hasSize(2);
        for (RecordedRequest request : REQUESTS) {
            assertThat(request.method()).isEqualTo("POST");
            assertThat(request.authorization()).isEqualTo("Bearer test-key");
            Map<String, Object> body = mapper.readValue(request.body(), Map.class);
            assertThat(body.get("model")).isEqualTo("stub-model");
            List<Map<String, Object>> messages = messages(body);
            assertThat(messages).hasSizeGreaterThanOrEqualTo(2);
            assertThat(messages.get(0)).containsEntry("role", "system");
            assertThat(messages.get(0)).containsEntry("content", AiGeneratorService.SYSTEM_PROMPT);
            assertThat((String) messages.get(0).get("content"))
                    .contains("ONLY the raw JSON object")
                    .contains("No markdown, no code fences")
                    .contains("lowercase snake_case");
            assertThat(messages.get(1)).containsEntry("role", "user").containsEntry("content", prompt);
        }
        List<Map<String, Object>> retryMessages = messages(mapper.readValue(REQUESTS.get(1).body(), Map.class));
        assertThat(retryMessages).hasSize(4);
        assertThat(retryMessages.get(2)).containsEntry("role", "assistant");
        assertThat((String) retryMessages.get(2).get("content")).contains("```json");
        assertThat(retryMessages.get(3)).containsEntry("role", "user");
        assertThat((String) retryMessages.get(3).get("content"))
                .contains("was not valid JSON")
                .contains("ONLY the corrected raw JSON object");

        // The draft deploys unchanged through the normal metadata API and accepts records.
        String blueprintJson = mapper.writeValueAsString(JsonPath.read(response.body(), "$.blueprint"));
        HttpResponse<String> deploy = post("/api/sys/modules", blueprintJson);
        assertThat(deploy.statusCode()).as(deploy.body()).isEqualTo(201);
        assertThat((String) JsonPath.read(deploy.body(), "$.tableName")).isEqualTo("app_inventori");
        HttpResponse<String> record = post("/api/data/inventori",
                "{\"kod\":\"INV-001\",\"nama\":\"Kertas A4\",\"harga\":12.5,\"tarikh_luput\":\"2027-01-31\"}");
        assertThat(record.statusCode()).as(record.body()).isEqualTo(201);
    }

    @Test
    void acceptsFencedJsonOnFirstAttemptWithoutRetrying() throws Exception {
        REPLIES.add(new StubReply(200, chatEnvelope("Berikut ialah blueprint:\n```json\n" + TEMPAHAN_BLUEPRINT + "\n```")));

        HttpResponse<String> response = post("/api/sys/ai-generate", promptJson("Create a room booking app"));

        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
        assertThat((Boolean) JsonPath.read(response.body(), "$.simulated")).isFalse();
        assertThat((String) JsonPath.read(response.body(), "$.blueprint.moduleName")).isEqualTo("tempahan");
        List<String> fields = JsonPath.read(response.body(), "$.blueprint.fields[*].name");
        assertThat(fields).containsExactly("bilik", "tarikh_mula", "jumlah");
        assertThat(REQUESTS).hasSize(1);
    }

    @Test
    void returnsBadGatewayWhenBothAttemptsAreInvalid() throws Exception {
        REPLIES.add(new StubReply(200, chatEnvelope("{not json")));
        REPLIES.add(new StubReply(200, chatEnvelope(
                "{\"moduleName\":\"inventori\",\"label\":\"Inventori\",\"softDelete\":true,\"fields\":[]}")));

        HttpResponse<String> response = post("/api/sys/ai-generate", promptJson("inventory"));

        assertThat(response.statusCode()).isEqualTo(502);
        assertThat(contentType(response)).contains("application/problem+json");
        assertThat((String) JsonPath.read(response.body(), "$.title")).isEqualTo("AI generation failed");
        List<String> errors = JsonPath.read(response.body(), "$.errors");
        assertThat(errors).hasSize(1);
        assertThat(errors.getFirst())
                .contains("'stub-model'")
                .contains("after 2 attempts")
                .contains("failed validation")
                .contains("fields must contain at least one field");
        assertThat(REQUESTS).hasSize(2);
    }

    @Test
    void rejectsBlankPromptWithoutCallingTheModel() throws Exception {
        HttpResponse<String> blank = post("/api/sys/ai-generate", promptJson("   "));
        assertThat(blank.statusCode()).isEqualTo(400);
        assertThat(contentType(blank)).contains("application/problem+json");
        assertThat((String) JsonPath.read(blank.body(), "$.title")).isEqualTo("Invalid generation prompt");
        List<String> errors = JsonPath.read(blank.body(), "$.errors");
        assertThat(errors).anyMatch(error -> error.contains("prompt is required"));
        assertThat(REQUESTS).isEmpty();
    }

    @Test
    void mapsProviderErrorToBadGatewayWithoutRetry() throws Exception {
        REPLIES.add(new StubReply(503, "{\"error\":{\"message\":\"model overloaded\"}}"));

        HttpResponse<String> response = post("/api/sys/ai-generate", promptJson("inventory"));

        assertThat(response.statusCode()).isEqualTo(502);
        assertThat(contentType(response)).contains("application/problem+json");
        assertThat((String) JsonPath.read(response.body(), "$.title")).isEqualTo("AI generation failed");
        List<String> errors = JsonPath.read(response.body(), "$.errors");
        assertThat(errors.getFirst()).contains("HTTP 503").contains("model overloaded");
        assertThat(REQUESTS).hasSize(1);
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> messages(Map<String, Object> body) {
        return (List<Map<String, Object>>) body.get("messages");
    }

    private String promptJson(String prompt) {
        return mapper.writeValueAsString(Map.of("prompt", prompt));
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

    private static String chatEnvelope(String content) {
        return new ObjectMapper().writeValueAsString(Map.of(
                "id", "chatcmpl-stub",
                "object", "chat.completion",
                "choices", List.of(Map.of(
                        "index", 0,
                        "message", Map.of("role", "assistant", "content", content),
                        "finish_reason", "stop"))));
    }

    private record StubReply(int status, String body) {}

    private record RecordedRequest(String method, String authorization, String body) {}

    private static final String INVENTORI_BLUEPRINT = """
            {
              "moduleName": "inventori",
              "label": "Inventori",
              "softDelete": true,
              "fields": [
                {"name": "kod", "label": "Kod", "type": "string", "required": true, "unique": true, "maxLength": 40},
                {"name": "nama", "label": "Nama", "type": "string", "required": true, "maxLength": 160},
                {"name": "harga", "label": "Harga", "type": "decimal", "defaultValue": 0},
                {"name": "tarikh_luput", "label": "Tarikh Luput", "type": "date"}
              ]
            }
            """;

    private static final String TEMPAHAN_BLUEPRINT = """
            {
              "moduleName": "tempahan",
              "label": "Tempahan",
              "softDelete": true,
              "fields": [
                {"name": "bilik", "label": "Bilik", "type": "string", "required": true, "maxLength": 80},
                {"name": "tarikh_mula", "label": "Tarikh Mula", "type": "date"},
                {"name": "jumlah", "label": "Jumlah", "type": "decimal", "defaultValue": 0.0}
              ]
            }
            """;
}
