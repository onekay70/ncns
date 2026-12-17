package io.nocode.framework.notify;

import static org.assertj.core.api.Assertions.assertThat;

import com.jayway.jsonpath.JsonPath;
import io.nocode.framework.testsupport.TestAuth;
import jakarta.mail.Address;
import jakarta.mail.Message;
import jakarta.mail.Session;
import jakarta.mail.internet.MimeMessage;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mail.MailSendException;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * Workflow notification email coverage using a capturing {@link JavaMailSender} bean (the
 * SMTP host is blank, so Spring Boot's own mail auto-configuration stays inactive).
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(WorkflowNotificationMailIntegrationTest.CapturingMailConfiguration.class)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class WorkflowNotificationMailIntegrationTest {

    private static final Path DATA_DIRECTORY =
            Path.of("target/test-data/workflow-notify-mail-" + UUID.randomUUID()).toAbsolutePath();

    private static final String MODULE = "notify_mail_uji";

    private static final String ROLE = "MAIL_APPROVER";

    private static final String PASSWORD = "mail-pass-123";

    private static final CapturingMailSender MAIL = new CapturingMailSender();

    @DynamicPropertySource
    static void configure(DynamicPropertyRegistry registry) {
        registry.add("spring.boot.admin.client.enabled", () -> "false");
        registry.add("spring.thymeleaf.check-template-location", () -> "false");
        registry.add("app.database.embedded.data-dir", DATA_DIRECTORY::toString);
        registry.add("app.database.embedded.port", () -> "0");
        // Private webhook targets stay refused by default in this context.
        registry.add("app.notifications.from", () -> "workflow-bot@example.test");
        registry.add("app.notifications.webhook-timeout", () -> "2s");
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

    private String baseUrl;

    private String adminToken;

    @BeforeAll
    void setUp() throws Exception {
        int port = Integer.parseInt(environment.getProperty("local.server.port"));
        baseUrl = "http://127.0.0.1:" + port;
        adminToken = TestAuth.adminToken(baseUrl, http);

        String blueprint = """
                {
                  "moduleName": "notify_mail_uji",
                  "label": "Cuti Mel Notifikasi",
                  "softDelete": false,
                  "fields": [{"name": "nama", "label": "Nama", "type": "string", "required": true}],
                  "workflow": {
                    "initialStatus": "BARU",
                    "transitions": [
                      {"action": "LULUS", "label": "Luluskan", "from": "BARU", "to": "LULUS",
                       "allowedRoles": ["SUPER_ADMIN"], "requireRemarks": true,
                       "notifications": {"notifyRoles": ["MAIL_APPROVER"],
                                         "webhookUrl": "http://127.0.0.1:9/internal-hook"}}
                    ]
                  }
                }
                """;
        HttpResponse<String> createdModule = json("POST", "/api/sys/modules", blueprint, adminToken);
        assertThat(createdModule.statusCode()).as(createdModule.body()).isEqualTo(201);

        jdbcTemplate.update("insert into _sys_roles (role_code, role_name) values (?, 'Mail Approver')", ROLE);
        createUser("mail_approver1", "approver1@example.test", true, ROLE);
        createUser("mail_approver2", "  approver2@example.test  ", true, ROLE);
        createUser("mail_inactive", "inactive@example.test", false, ROLE);
        createUser("mail_noemail", null, true, ROLE);
        createUser("mail_blankemail", "   ", true, ROLE);
        createUser("mail_other", "other@example.test", true, null);
    }

    @AfterAll
    void tearDown() {
        jdbcTemplate.execute("drop table if exists app_" + MODULE);
        jdbcTemplate.update("delete from _sys_modules where module_key = ?", MODULE);
        jdbcTemplate.update("delete from _sys_roles where role_code = ?", ROLE);
        jdbcTemplate.update("""
                delete from _sys_users where username in
                ('mail_approver1', 'mail_approver2', 'mail_inactive', 'mail_noemail', 'mail_blankemail', 'mail_other')
                """);
    }

    @Test
    void emailsActiveRoleHoldersInBccRecordsDeliveryAndIsolatesFailures() throws Exception {
        JavaMailSender sender = mailSenderProvider.getIfAvailable();
        assertThat(sender).isSameAs(MAIL);

        long id = createRecord("Permohonan Mel");
        HttpResponse<String> approved = json("POST", "/api/data/" + MODULE + "/" + id + "/transition",
                "{\"action\":\"LULUS\",\"remarks\":\"Dokumen lengkap\"}", adminToken);
        assertThat(approved.statusCode()).as(approved.body()).isEqualTo(200);
        assertThat((String) JsonPath.read(approved.body(), "$.workflow_status")).isEqualTo("LULUS");

        // Exactly one email to the two active role holders with usable addresses.
        assertThat(MAIL.sent).hasSize(1);
        MimeMessage message = MAIL.sent.getFirst();
        assertThat(addresses(message.getFrom())).containsExactly("workflow-bot@example.test");
        assertThat(addresses(message.getRecipients(Message.RecipientType.TO)))
                .containsExactly("workflow-bot@example.test");
        assertThat(addresses(message.getRecipients(Message.RecipientType.BCC)))
                .containsExactlyInAnyOrder("approver1@example.test", "approver2@example.test");
        assertThat(message.getSubject())
                .contains("[Workflow]", "Cuti Mel Notifikasi", "#" + id, "Luluskan (LULUS) -> LULUS");
        assertThat(String.valueOf(message.getContent()))
                .contains("notify_mail_uji", "BARU -> LULUS", "Dokumen lengkap", "Performed by:  admin");

        List<Map<String, Object>> entries = auditEntries(MODULE, id);
        assertThat(entries).hasSize(3);
        assertThat(entries.get(0).get("action")).isEqualTo("NOTIFICATION");
        Map<String, Object> details = (Map<String, Object>) entries.get(0).get("newData");
        Map<String, Object> email = (Map<String, Object>) details.get("email");
        assertThat(email).containsEntry("status", "SENT");
        assertThat(((Number) email.get("recipientCount")).intValue()).isEqualTo(2);
        assertThat((List<String>) email.get("roles")).containsExactly(ROLE);
        assertThat(email).doesNotContainKeys("error", "recipients");

        // Loopback webhook targets are refused by default (SSRF guard) and recorded as FAILED.
        Map<String, Object> webhook = (Map<String, Object>) details.get("webhook");
        assertThat(webhook).containsEntry("status", "FAILED");
        assertThat((String) webhook.get("error")).contains("private, loopback or link-local");
        assertThat(webhook).doesNotContainKey("httpStatus");

        // When the mail server throws, the transition still commits and reports success.
        long failingId = createRecord("Permohonan SMTP Gagal");
        MAIL.failure = new MailSendException("SMTP down for test");
        try {
            HttpResponse<String> stillApproved = json("POST",
                    "/api/data/" + MODULE + "/" + failingId + "/transition",
                    "{\"action\":\"LULUS\",\"remarks\":\"Tetap lulus\"}", adminToken);
            assertThat(stillApproved.statusCode()).as(stillApproved.body()).isEqualTo(200);
            assertThat((String) JsonPath.read(stillApproved.body(), "$.workflow_status")).isEqualTo("LULUS");
        } finally {
            MAIL.failure = null;
        }
        assertThat(MAIL.sent).hasSize(1);

        List<Map<String, Object>> failingEntries = auditEntries(MODULE, failingId);
        assertThat(failingEntries).hasSize(3);
        assertThat(failingEntries.get(0).get("action")).isEqualTo("NOTIFICATION");
        Map<String, Object> failingDetails = (Map<String, Object>) failingEntries.get(0).get("newData");
        Map<String, Object> failedEmail = (Map<String, Object>) failingDetails.get("email");
        assertThat(failedEmail).containsEntry("status", "FAILED");
        assertThat((String) failedEmail.get("error")).contains("SMTP down for test");
    }

    private void createUser(String username, String email, boolean active, String roleCode) {
        UUID userId = jdbcTemplate.queryForObject("""
                insert into _sys_users (username, password_hash, full_name, email, active)
                values (?, ?, ?, ?, ?)
                returning id
                """, UUID.class, username, passwordEncoder.encode(PASSWORD), username, email, active);
        if (roleCode != null) {
            jdbcTemplate.update("""
                    insert into _sys_user_roles (user_id, role_id)
                    select ?, id from _sys_roles where role_code = ?
                    """, userId, roleCode);
        }
    }

    private long createRecord(String nama) throws Exception {
        HttpResponse<String> created = json("POST", "/api/data/" + MODULE,
                "{\"nama\":\"" + nama + "\"}", adminToken);
        assertThat(created.statusCode()).as(created.body()).isEqualTo(201);
        Number id = JsonPath.read(created.body(), "$.id");
        return id.longValue();
    }

    private List<Map<String, Object>> auditEntries(String moduleName, long recordId) throws Exception {
        HttpResponse<String> listed = json("GET",
                "/api/sys/audit-logs?moduleName=" + moduleName + "&recordId=" + recordId, null, adminToken);
        assertThat(listed.statusCode()).as(listed.body()).isEqualTo(200);
        return JsonPath.read(listed.body(), "$");
    }

    private static List<String> addresses(Address[] addresses) {
        if (addresses == null) {
            return List.of();
        }
        return Arrays.stream(addresses).map(Address::toString).toList();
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

    @TestConfiguration
    static class CapturingMailConfiguration {

        @Bean
        JavaMailSender capturingMailSender() {
            return MAIL;
        }
    }

    static class CapturingMailSender implements JavaMailSender {

        final List<MimeMessage> sent = new CopyOnWriteArrayList<>();

        volatile RuntimeException failure;

        @Override
        public MimeMessage createMimeMessage() {
            return new MimeMessage(Session.getInstance(new Properties()));
        }

        @Override
        public MimeMessage createMimeMessage(InputStream contentStream) {
            throw new UnsupportedOperationException("createMimeMessage(InputStream) is not used");
        }

        @Override
        public void send(MimeMessage mimeMessage) {
            RuntimeException current = failure;
            if (current != null) {
                throw current;
            }
            sent.add(mimeMessage);
        }

        @Override
        public void send(MimeMessage... mimeMessages) {
            for (MimeMessage message : mimeMessages) {
                send(message);
            }
        }

        @Override
        public void send(SimpleMailMessage simpleMessage) {
            throw new UnsupportedOperationException("SimpleMailMessage is not used");
        }

        @Override
        public void send(SimpleMailMessage... simpleMessages) {
            throw new UnsupportedOperationException("SimpleMailMessage is not used");
        }
    }
}
