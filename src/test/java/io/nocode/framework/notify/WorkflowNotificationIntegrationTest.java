package io.nocode.framework.notify;

import static org.assertj.core.api.Assertions.assertThat;

import com.jayway.jsonpath.JsonPath;
import com.sun.net.httpserver.HttpServer;
import io.nocode.framework.testsupport.TestAuth;
import java.net.InetSocketAddress;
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
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * End-to-end coverage for workflow transition notifications with no SMTP host configured:
 * metadata and bundle round-trips, webhook delivery to a local HTTP server, graceful email
 * skipping, delivery audit rows and failure isolation.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class WorkflowNotificationIntegrationTest {

    private static final Path DATA_DIRECTORY =
            Path.of("target/test-data/workflow-notify-" + UUID.randomUUID()).toAbsolutePath();

    private static final String MODULE = "notify_cuti_uji";

    private static final String PLAIN_MODULE = "notify_plain_uji";

    private static final String ROLE = "NOTIFY_APPROVER";

    private static final String APPROVER_USER = "notify_approver";

    private static final String APPROVER_EMAIL = "notify_approver@example.test";

    private static final String USER_PASSWORD = "notify-pass-123";

    @DynamicPropertySource
    static void configure(DynamicPropertyRegistry registry) {
        registry.add("spring.boot.admin.client.enabled", () -> "false");
        registry.add("spring.thymeleaf.check-template-location", () -> "false");
        registry.add("app.database.embedded.data-dir", DATA_DIRECTORY::toString);
        registry.add("app.database.embedded.port", () -> "0");
        // The test webhook receiver listens on loopback, which is refused by default.
        registry.add("app.notifications.allow-private-webhook-hosts", () -> "true");
        registry.add("app.notifications.webhook-timeout", () -> "3s");
        registry.add("app.notifications.from", () -> "workflow-bot@example.test");
    }

    @Autowired
    private Environment environment;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @Autowired
    private ObjectProvider<JavaMailSender> mailSenderProvider;

    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .build();

    private final ObjectMapper objectMapper = new ObjectMapper();

    private final List<String> receivedWebhookBodies = new CopyOnWriteArrayList<>();

    private HttpServer webhookServer;

    private String baseUrl;

    private String adminToken;

    private String hookUrl;

    private String failUrl;

    @BeforeAll
    void setUp() throws Exception {
        webhookServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        webhookServer.createContext("/hook", exchange -> {
            receivedWebhookBodies.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] response = "ok".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, response.length);
            exchange.getResponseBody().write(response);
            exchange.close();
        });
        webhookServer.createContext("/fail", exchange -> {
            exchange.getRequestBody().readAllBytes();
            byte[] response = "boom".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(500, response.length);
            exchange.getResponseBody().write(response);
            exchange.close();
        });
        webhookServer.start();
        int webhookPort = webhookServer.getAddress().getPort();
        hookUrl = "http://127.0.0.1:" + webhookPort + "/hook?token=secret";
        failUrl = "http://127.0.0.1:" + webhookPort + "/fail";

        int port = Integer.parseInt(environment.getProperty("local.server.port"));
        baseUrl = "http://127.0.0.1:" + port;
        adminToken = TestAuth.adminToken(baseUrl, http);

        String blueprint = """
                {
                  "moduleName": "notify_cuti_uji",
                  "label": "Cuti Notifikasi",
                  "softDelete": true,
                  "fields": [
                    {"name": "nama", "label": "Nama", "type": "string", "required": true, "maxLength": 120}
                  ],
                  "workflow": {
                    "initialStatus": "DRAFT",
                    "transitions": [
                      {"action": "SUBMIT", "label": "Hantar Semakan", "from": "DRAFT", "to": "PENDING_REVIEW",
                       "allowedRoles": ["SUPER_ADMIN"],
                       "notifications": {"notifyRoles": ["NOTIFY_APPROVER"], "webhookUrl": "%s"}},
                      {"action": "APPROVE", "label": "Luluskan", "from": "PENDING_REVIEW", "to": "APPROVED",
                       "allowedRoles": ["SUPER_ADMIN"]},
                      {"action": "TOLAK", "label": "Tolak", "from": "PENDING_REVIEW", "to": "REJECTED",
                       "allowedRoles": ["SUPER_ADMIN"], "requireRemarks": true,
                       "notifications": {"webhookUrl": "%s"}},
                      {"action": "NAIK_TARAF", "label": "Naik Taraf", "from": "PENDING_REVIEW", "to": "ESCALATED",
                       "allowedRoles": ["SUPER_ADMIN"],
                       "notifications": {"webhookUrl": "http://127.0.0.1:1/closed"}}
                    ]
                  }
                }
                """.formatted(hookUrl, failUrl);
        HttpResponse<String> created = json("POST", "/api/sys/modules", blueprint, adminToken);
        assertThat(created.statusCode()).as(created.body()).isEqualTo(201);

        jdbcTemplate.update("insert into _sys_roles (role_code, role_name) values (?, 'Notify Approver')", ROLE);
        UUID userId = jdbcTemplate.queryForObject("""
                insert into _sys_users (username, password_hash, full_name, email, active)
                values (?, ?, ?, ?, true)
                returning id
                """, UUID.class, APPROVER_USER, passwordEncoder.encode(USER_PASSWORD),
                "Notify Approver", APPROVER_EMAIL);
        jdbcTemplate.update("""
                insert into _sys_user_roles (user_id, role_id)
                select ?, id from _sys_roles where role_code = ?
                """, userId, ROLE);
    }

    @AfterAll
    void tearDown() {
        if (webhookServer != null) {
            webhookServer.stop(0);
        }
        jdbcTemplate.execute("drop table if exists app_" + MODULE);
        jdbcTemplate.execute("drop table if exists app_" + PLAIN_MODULE);
        jdbcTemplate.update("delete from _sys_modules where module_key in (?, ?)", MODULE, PLAIN_MODULE);
        jdbcTemplate.update("delete from _sys_roles where role_code = ?", ROLE);
        jdbcTemplate.update("delete from _sys_users where username = ?", APPROVER_USER);
    }

    @Test
    @Order(1)
    void metadataAndBlueprintBundleRoundTripNotificationHooks() throws Exception {
        // No SMTP host is configured in this context, so no mail sender bean exists.
        assertThat(mailSenderProvider.getIfAvailable()).isNull();

        HttpResponse<String> schema = json("GET", "/api/sys/modules/" + MODULE, null, adminToken);
        assertThat(schema.statusCode()).as(schema.body()).isEqualTo(200);
        assertThat((List<String>) JsonPath.read(schema.body(),
                "$.workflow.transitions[0].notifications.notifyRoles")).containsExactly(ROLE);
        assertThat((String) JsonPath.read(schema.body(),
                "$.workflow.transitions[0].notifications.webhookUrl")).isEqualTo(hookUrl);
        assertThat((Object) JsonPath.read(schema.body(), "$.workflow.transitions[1].notifications")).isNull();
        assertThat((List<String>) JsonPath.read(schema.body(),
                "$.workflow.transitions[2].notifications.notifyRoles")).isEmpty();
        assertThat((String) JsonPath.read(schema.body(),
                "$.workflow.transitions[2].notifications.webhookUrl")).isEqualTo(failUrl);
        assertThat((String) JsonPath.read(schema.body(),
                "$.workflow.transitions[3].notifications.webhookUrl")).isEqualTo("http://127.0.0.1:1/closed");

        HttpResponse<String> exported = json("GET", "/api/sys/export-blueprints", null, adminToken);
        assertThat(exported.statusCode()).as(exported.body()).isEqualTo(200);
        assertThat(exported.body()).contains("\"notifyRoles\"", "\"NOTIFY_APPROVER\"", hookUrl);
        JsonNode root = objectMapper.readTree(exported.body());
        JsonNode moduleNode = null;
        for (JsonNode candidate : root.get("modules")) {
            if (MODULE.equals(candidate.get("moduleName").stringValue())) {
                moduleNode = candidate;
            }
        }
        assertThat(moduleNode).isNotNull();
        JsonNode submitNotifications = moduleNode.get("workflow").get("transitions").get(0).get("notifications");
        assertThat(submitNotifications.get("notifyRoles").get(0).stringValue()).isEqualTo(ROLE);
        assertThat(submitNotifications.get("webhookUrl").stringValue()).isEqualTo(hookUrl);
        JsonNode plainNotifications = moduleNode.get("workflow").get("transitions").get(1).get("notifications");
        assertThat(plainNotifications == null || plainNotifications.isNull()).isTrue();

        HttpResponse<String> reimported = json("POST", "/api/sys/import-blueprints", exported.body(), adminToken);
        assertThat(reimported.statusCode()).as(reimported.body()).isEqualTo(200);
        HttpResponse<String> afterImport = json("GET", "/api/sys/modules/" + MODULE, null, adminToken);
        assertThat(afterImport.statusCode()).as(afterImport.body()).isEqualTo(200);
        assertThat((String) JsonPath.read(afterImport.body(),
                "$.workflow.transitions[0].notifications.webhookUrl")).isEqualTo(hookUrl);

        // Invalid notification hooks are rejected before any metadata changes.
        String badBlueprint = """
                {
                  "moduleName": "notify_bad_uji",
                  "label": "Bad Notify",
                  "softDelete": false,
                  "fields": [{"name": "nama", "label": "Nama", "type": "string"}],
                  "workflow": {
                    "initialStatus": "DRAFT",
                    "transitions": [
                      {"action": "SUBMIT", "label": "Hantar", "from": "DRAFT", "to": "PENDING",
                       "allowedRoles": ["SUPER_ADMIN"],
                       "notifications": {"webhookUrl": "ftp://example.test/hook"}}
                    ]
                  }
                }
                """;
        HttpResponse<String> bad = json("POST", "/api/sys/modules", badBlueprint, adminToken);
        assertThat(bad.statusCode()).as(bad.body()).isEqualTo(400);
        assertThat((List<String>) JsonPath.read(bad.body(), "$.errors"))
                .anyMatch(error -> error.contains("notifications.webhookUrl"));

        String emptyBlueprint = badBlueprint.replace("\"notify_bad_uji\"", "\"notify_empty_uji\"")
                .replace("{\"webhookUrl\": \"ftp://example.test/hook\"}", "{}");
        HttpResponse<String> empty = json("POST", "/api/sys/modules", emptyBlueprint, adminToken);
        assertThat(empty.statusCode()).as(empty.body()).isEqualTo(400);
        assertThat((List<String>) JsonPath.read(empty.body(), "$.errors"))
                .anyMatch(error -> error.contains("must configure notifyRoles or webhookUrl"));
    }

    @Test
    @Order(2)
    void transitionDeliversWebhookRecordsSkippedEmailAndSucceeds() throws Exception {
        long id = createRecord("Permohonan Notifikasi", adminToken);
        receivedWebhookBodies.clear();

        HttpResponse<String> submitted = json("POST", "/api/data/" + MODULE + "/" + id + "/transition",
                "{\"action\":\"SUBMIT\",\"remarks\":\"Mohon kelulusan\"}", adminToken);
        assertThat(submitted.statusCode()).as(submitted.body()).isEqualTo(200);
        assertThat((String) JsonPath.read(submitted.body(), "$.workflow_status")).isEqualTo("PENDING_REVIEW");
        assertThat((String) JsonPath.read(submitted.body(), "$.workflow_remarks")).isEqualTo("Mohon kelulusan");

        // Webhook payload is a JSON summary of the transition (no notification config secrets).
        assertThat(receivedWebhookBodies).hasSize(1);
        JsonNode payload = objectMapper.readTree(receivedWebhookBodies.getFirst());
        assertThat(payload.get("event").stringValue()).isEqualTo("workflow.transition");
        assertThat(payload.get("moduleName").stringValue()).isEqualTo(MODULE);
        assertThat(payload.get("moduleLabel").stringValue()).isEqualTo("Cuti Notifikasi");
        assertThat(payload.get("recordId").longValue()).isEqualTo(id);
        assertThat(payload.get("action").stringValue()).isEqualTo("SUBMIT");
        assertThat(payload.get("transitionLabel").stringValue()).isEqualTo("Hantar Semakan");
        assertThat(payload.get("fromStatus").stringValue()).isEqualTo("DRAFT");
        assertThat(payload.get("toStatus").stringValue()).isEqualTo("PENDING_REVIEW");
        assertThat(payload.get("remarks").stringValue()).isEqualTo("Mohon kelulusan");
        assertThat(payload.get("performedBy").stringValue()).isEqualTo("admin");
        assertThat(payload.get("occurredAt").stringValue()).isNotBlank();

        List<Map<String, Object>> entries = awaitAuditEntries(MODULE, id, adminToken, 3);
        assertThat(entries).hasSize(3);
        assertThat(entries.get(0).get("action")).isEqualTo("NOTIFICATION");
        assertThat(entries.get(1).get("action")).isEqualTo("WORKFLOW_TRANSITION");
        assertThat(entries.get(2).get("action")).isEqualTo("CREATE");

        Map<String, Object> notification = entries.get(0);
        assertThat(notification.get("performedBy")).isEqualTo("admin");
        assertThat(notification.get("moduleName")).isEqualTo(MODULE);
        assertThat(((Number) notification.get("recordId")).longValue()).isEqualTo(id);
        assertThat(notification.get("oldData")).isNull();
        assertThat((String) notification.get("ipAddress")).isNotBlank();
        Map<String, Object> details = (Map<String, Object>) notification.get("newData");
        assertThat(details).containsEntry("action", "SUBMIT")
                .containsEntry("transitionLabel", "Hantar Semakan")
                .containsEntry("fromStatus", "DRAFT")
                .containsEntry("toStatus", "PENDING_REVIEW")
                .containsEntry("remarks", "Mohon kelulusan")
                .containsEntry("performedBy", "admin");
        assertThat((String) details.get("occurredAt")).isNotBlank();

        Map<String, Object> email = (Map<String, Object>) details.get("email");
        assertThat(email).containsEntry("status", "SKIPPED");
        assertThat((List<String>) email.get("roles")).containsExactly(ROLE);
        assertThat(((Number) email.get("recipientCount")).intValue()).isEqualTo(1);
        assertThat((String) email.get("reason")).contains("SMTP is not configured");

        Map<String, Object> webhook = (Map<String, Object>) details.get("webhook");
        assertThat(webhook).containsEntry("status", "DELIVERED");
        assertThat(((Number) webhook.get("httpStatus")).intValue()).isEqualTo(200);
        assertThat((String) webhook.get("target")).isEqualTo("http://127.0.0.1:" + new URI(hookUrl).getPort());

        // Query-string secrets are not persisted in the audit trail.
        HttpResponse<String> rawAudit = json("GET",
                "/api/sys/audit-logs?moduleName=" + MODULE + "&recordId=" + id, null, adminToken);
        assertThat(rawAudit.statusCode()).as(rawAudit.body()).isEqualTo(200);
        assertThat(rawAudit.body()).doesNotContain("token=secret");
    }

    @Test
    @Order(3)
    void webhookFailuresAreRecordedButNeverFailTheTransition() throws Exception {
        long id = createRecord("Permohonan Gagal Webhook", adminToken);
        String path = "/api/data/" + MODULE + "/" + id + "/transition";
        assertThat(json("POST", path, "{\"action\":\"SUBMIT\"}", adminToken).statusCode()).isEqualTo(200);

        // Webhook answers HTTP 500: the transition still commits and reports success.
        HttpResponse<String> rejected = json("POST", path,
                "{\"action\":\"TOLAK\",\"remarks\":\"Dokumen tidak lengkap\"}", adminToken);
        assertThat(rejected.statusCode()).as(rejected.body()).isEqualTo(200);
        assertThat((String) JsonPath.read(rejected.body(), "$.workflow_status")).isEqualTo("REJECTED");

        List<Map<String, Object>> entries = awaitAuditEntries(MODULE, id, adminToken, 5);
        assertThat(entries).hasSize(5);
        assertThat(entries.get(0).get("action")).isEqualTo("NOTIFICATION");
        Map<String, Object> details = (Map<String, Object>) entries.get(0).get("newData");
        assertThat(details).containsEntry("action", "TOLAK");
        assertThat(details).doesNotContainKey("email");
        Map<String, Object> webhook = (Map<String, Object>) details.get("webhook");
        assertThat(webhook).containsEntry("status", "FAILED");
        assertThat(((Number) webhook.get("httpStatus")).intValue()).isEqualTo(500);
        assertThat((String) webhook.get("error")).isEqualTo("Webhook returned HTTP 500");

        // Unreachable webhook port: still a successful transition, recorded as FAILED.
        long unreachableId = createRecord("Permohonan Port Tertutup", adminToken);
        String unreachablePath = "/api/data/" + MODULE + "/" + unreachableId + "/transition";
        assertThat(json("POST", unreachablePath, "{\"action\":\"SUBMIT\"}", adminToken).statusCode()).isEqualTo(200);
        HttpResponse<String> escalated = json("POST", unreachablePath, "{\"action\":\"NAIK_TARAF\"}", adminToken);
        assertThat(escalated.statusCode()).as(escalated.body()).isEqualTo(200);
        assertThat((String) JsonPath.read(escalated.body(), "$.workflow_status")).isEqualTo("ESCALATED");

        // SUBMIT also carries notification hooks, so the record has two NOTIFICATION rows.
        List<Map<String, Object>> unreachableEntries = awaitAuditEntries(MODULE, unreachableId, adminToken, 5);
        assertThat(unreachableEntries).hasSize(5);
        assertThat(unreachableEntries).extracting(entry -> entry.get("action"))
                .containsExactly("NOTIFICATION", "WORKFLOW_TRANSITION", "NOTIFICATION",
                        "WORKFLOW_TRANSITION", "CREATE");
        Map<String, Object> unreachableDetails = (Map<String, Object>) unreachableEntries.get(0).get("newData");
        assertThat(unreachableDetails).containsEntry("action", "NAIK_TARAF");
        Map<String, Object> failedWebhook = (Map<String, Object>) unreachableDetails.get("webhook");
        assertThat(failedWebhook).containsEntry("status", "FAILED");
        assertThat((String) failedWebhook.get("target")).isEqualTo("http://127.0.0.1:1");
        assertThat((String) failedWebhook.get("error")).isNotBlank();
        Map<String, Object> submitDetails = (Map<String, Object>) unreachableEntries.get(2).get("newData");
        assertThat(submitDetails).containsEntry("action", "SUBMIT");
        assertThat((Map<String, Object>) submitDetails.get("webhook")).containsEntry("status", "DELIVERED");
    }

    @Test
    @Order(4)
    void transitionsWithoutNotificationsAddNoNotificationAuditRows() throws Exception {
        String blueprint = """
                {
                  "moduleName": "notify_plain_uji",
                  "label": "Plain Notify",
                  "softDelete": false,
                  "fields": [{"name": "nama", "label": "Nama", "type": "string", "required": true}],
                  "workflow": {
                    "initialStatus": "DRAFT",
                    "transitions": [
                      {"action": "SUBMIT", "label": "Hantar", "from": "DRAFT", "to": "PENDING",
                       "allowedRoles": ["SUPER_ADMIN"]}
                    ]
                  }
                }
                """;
        HttpResponse<String> createdModule = json("POST", "/api/sys/modules", blueprint, adminToken);
        assertThat(createdModule.statusCode()).as(createdModule.body()).isEqualTo(201);

        long id = createRecordFor(PLAIN_MODULE, "{\"nama\":\"Tiada Notifikasi\"}", adminToken);
        int before = receivedWebhookBodies.size();
        HttpResponse<String> moved = json("POST", "/api/data/" + PLAIN_MODULE + "/" + id + "/transition",
                "{\"action\":\"SUBMIT\"}", adminToken);
        assertThat(moved.statusCode()).as(moved.body()).isEqualTo(200);

        List<Map<String, Object>> entries = auditEntries(PLAIN_MODULE, id, adminToken);
        assertThat(entries).hasSize(2);
        assertThat(entries).extracting(entry -> entry.get("action"))
                .containsExactly("WORKFLOW_TRANSITION", "CREATE");
        assertThat(receivedWebhookBodies).hasSize(before);
    }

    private List<Map<String, Object>> awaitAuditEntries(
            String moduleName, long recordId, String token, int minEntries) throws Exception {
        long deadline = System.currentTimeMillis() + 5000;
        List<Map<String, Object>> entries = auditEntries(moduleName, recordId, token);
        while (entries.size() < minEntries && System.currentTimeMillis() < deadline) {
            Thread.sleep(50);
            entries = auditEntries(moduleName, recordId, token);
        }
        return entries;
    }

    private List<Map<String, Object>> auditEntries(String moduleName, long recordId, String token)
            throws Exception {
        HttpResponse<String> listed = json("GET",
                "/api/sys/audit-logs?moduleName=" + moduleName + "&recordId=" + recordId, null, token);
        assertThat(listed.statusCode()).as(listed.body()).isEqualTo(200);
        return JsonPath.read(listed.body(), "$");
    }

    private long createRecord(String nama, String token) throws Exception {
        return createRecordFor(MODULE, "{\"nama\":\"" + nama + "\"}", token);
    }

    private long createRecordFor(String moduleName, String body, String token) throws Exception {
        HttpResponse<String> created = json("POST", "/api/data/" + moduleName, body, token);
        assertThat(created.statusCode()).as(created.body()).isEqualTo(201);
        Number id = JsonPath.read(created.body(), "$.id");
        return id.longValue();
    }

    private HttpResponse<String> json(String method, String path, String body, String token) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(baseUrl + path))
                .timeout(Duration.ofSeconds(30));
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
}
