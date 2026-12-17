package io.nocode.framework.dashboard;

import static org.assertj.core.api.Assertions.assertThat;

import com.jayway.jsonpath.JsonPath;
import io.nocode.framework.testsupport.TestAuth;
import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class DashboardExportIntegrationTest {

    private static final Path DATA_DIRECTORY =
            Path.of("target/test-data/dashboard-export-" + UUID.randomUUID()).toAbsolutePath();

    private static final String CUTI = "dash_cuti_uji";

    private static final String PLAIN = "dash_plain_uji";

    private static final String VIEWER_ROLE = "DASH_VIEWER";

    private static final String NOBODY_ROLE = "DASH_NOBODY";

    private static final String VIEWER_USER = "dash_viewer";

    private static final String NOBODY_USER = "dash_nobody";

    private static final String USER_PASSWORD = "dash-pass-123";

    private static final String WORKFLOW_BLUEPRINT = """
            {
              "moduleName": "dash_cuti_uji",
              "label": "Cuti Dashboard",
              "softDelete": true,
              "fields": [
                {"name": "nama", "label": "Nama", "type": "string", "required": true, "maxLength": 120},
                {"name": "catatan", "label": "Catatan", "type": "text", "maxLength": 500},
                {"name": "jumlah", "label": "Jumlah", "type": "integer"},
                {"name": "kadar", "label": "Kadar", "type": "decimal"},
                {"name": "aktif", "label": "Aktif", "type": "boolean"},
                {"name": "butir", "label": "Butir", "type": "jsonb"}
              ],
              "workflow": {
                "initialStatus": "DRAFT",
                "transitions": [
                  {"action": "SUBMIT", "label": "Hantar", "from": "DRAFT", "to": "PENDING_REVIEW",
                   "allowedRoles": ["DASH_VIEWER", "SUPER_ADMIN"]},
                  {"action": "APPROVE", "label": "Luluskan", "from": "PENDING_REVIEW", "to": "APPROVED",
                   "allowedRoles": ["DASH_VIEWER", "SUPER_ADMIN"]}
                ]
              }
            }
            """;

    private static final String PLAIN_BLUEPRINT = """
            {
              "moduleName": "dash_plain_uji",
              "label": "Laporan Biasa",
              "softDelete": false,
              "fields": [
                {"name": "tajuk", "label": "Tajuk", "type": "string", "required": true},
                {"name": "nota", "label": "Nota", "type": "text"}
              ]
            }
            """;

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

    private final ObjectMapper objectMapper = new ObjectMapper();

    private String baseUrl;

    private String adminToken;

    private String viewerToken;

    private String nobodyToken;

    private long cutiDraftId;

    private long cutiPendingId;

    private long cutiApprovedId;

    private long cutiDeletedId;

    @BeforeAll
    void setUp() throws Exception {
        int port = Integer.parseInt(environment.getProperty("local.server.port"));
        baseUrl = "http://127.0.0.1:" + port;
        adminToken = TestAuth.adminToken(baseUrl, http);

        HttpResponse<String> cuti = json("POST", "/api/sys/modules", WORKFLOW_BLUEPRINT, adminToken);
        assertThat(cuti.statusCode()).as(cuti.body()).isEqualTo(201);
        HttpResponse<String> plain = json("POST", "/api/sys/modules", PLAIN_BLUEPRINT, adminToken);
        assertThat(plain.statusCode()).as(plain.body()).isEqualTo(201);

        jdbcTemplate.update(
                "insert into _sys_roles (role_code, role_name) values (?, 'Dash Viewer'), (?, 'Dash Nobody')",
                VIEWER_ROLE, NOBODY_ROLE);
        createUser(VIEWER_USER, VIEWER_ROLE);
        createUser(NOBODY_USER, NOBODY_ROLE);
        // Viewer may READ the workflow module only.
        grant(VIEWER_ROLE, CUTI, false, true, false, false);

        viewerToken = TestAuth.login(baseUrl, http, VIEWER_USER, USER_PASSWORD);
        nobodyToken = TestAuth.login(baseUrl, http, NOBODY_USER, USER_PASSWORD);
    }

    @AfterAll
    void tearDown() {
        jdbcTemplate.execute("drop table if exists app_" + CUTI);
        jdbcTemplate.execute("drop table if exists app_" + PLAIN);
        jdbcTemplate.update("delete from _sys_modules where module_key in (?, ?)", CUTI, PLAIN);
        jdbcTemplate.update("delete from _sys_roles where role_code in (?, ?)", VIEWER_ROLE, NOBODY_ROLE);
        jdbcTemplate.update("delete from _sys_users where username in (?, ?)", VIEWER_USER, NOBODY_USER);
    }

    @Test
    @Order(1)
    void dashboardAndExportRequireAuthentication() throws Exception {
        HttpResponse<String> dashboard = json("GET", "/api/sys/dashboard-stats", null, null);
        assertThat(dashboard.statusCode()).isEqualTo(401);
        assertThat(dashboard.headers().firstValue("Content-Type").orElse("")).contains("problem+json");

        HttpResponse<byte[]> export = bytes("GET", "/api/data/" + CUTI + "/export?format=csv", null);
        assertThat(export.statusCode()).isEqualTo(401);
    }

    @Test
    @Order(2)
    void seedRecordsWorkflowAndDeletionForDashboardAndExport() throws Exception {
        Map<String, Object> draft = new LinkedHashMap<>();
        draft.put("nama", "Ahmad \"Bob\" Rahman, Jr.");
        draft.put("catatan", "Cuti, keluarga \"rapat\"\nSambungan baris — café");
        draft.put("jumlah", 3);
        draft.put("kadar", new BigDecimal("12.50"));
        draft.put("aktif", true);
        Map<String, Object> butir = new LinkedHashMap<>();
        butir.put("sebab", "keluarga");
        butir.put("bil", 2);
        draft.put("butir", butir);
        cutiDraftId = createRecord(CUTI, draft);

        Map<String, Object> pending = new LinkedHashMap<>();
        pending.put("nama", "Siti Aminah");
        pending.put("catatan", "Perlu kelulusan");
        pending.put("jumlah", 1);
        pending.put("kadar", new BigDecimal("8.5"));
        pending.put("aktif", false);
        pending.put("butir", Map.of("nota", "biasa"));
        cutiPendingId = createRecord(CUTI, pending);

        Map<String, Object> approved = new LinkedHashMap<>();
        approved.put("nama", "Siti Nurhaliza");
        approved.put("catatan", "Sudah lulus");
        approved.put("jumlah", 2);
        approved.put("kadar", new BigDecimal("10"));
        approved.put("aktif", true);
        approved.put("butir", Map.of("sebab", "kursus"));
        cutiApprovedId = createRecord(CUTI, approved);

        cutiDeletedId = createRecord(CUTI, Map.of("nama", "Rekod Dipadam", "aktif", true));
        assertThat(json("DELETE", "/api/data/" + CUTI + "/" + cutiDeletedId, null, adminToken).statusCode())
                .isEqualTo(204);

        // Move one record into PENDING_REVIEW and another through to APPROVED.
        assertThat(transition(cutiPendingId, "SUBMIT").statusCode()).isEqualTo(200);
        HttpResponse<String> submitApproved = transition(cutiApprovedId, "SUBMIT");
        assertThat(submitApproved.statusCode()).as(submitApproved.body()).isEqualTo(200);
        HttpResponse<String> approve = transition(cutiApprovedId, "APPROVE");
        assertThat(approve.statusCode()).as(approve.body()).isEqualTo(200);
        assertThat((String) JsonPath.read(approve.body(), "$.workflow_status")).isEqualTo("APPROVED");

        // Two plain records (no workflow, hard delete), one of them updated for an UPDATE audit row.
        long plainId = createRecord(PLAIN, Map.of("tajuk", "Laporan Bulanan", "nota", "Ringkasan Januari"));
        createRecord(PLAIN, Map.of("tajuk", "Laporan Tahunan", "nota", "Ringkasan 2026"));
        HttpResponse<String> updated = json("PUT", "/api/data/" + PLAIN + "/" + plainId,
                "{\"nota\":\"Ringkasan Januari (dikemas kini)\"}", adminToken);
        assertThat(updated.statusCode()).as(updated.body()).isEqualTo(200);
    }

    @Test
    @Order(3)
    void superAdminDashboardShowsEveryModuleCountsPendingApprovalsAndAuditFeed() throws Exception {
        HttpResponse<String> response = json("GET", "/api/sys/dashboard-stats", null, adminToken);
        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
        String body = response.body();

        assertThat((Boolean) JsonPath.read(body, "$.superAdmin")).isTrue();
        assertThat((Integer) JsonPath.read(body, "$.moduleCount")).isEqualTo(2);
        assertThat(((Number) JsonPath.read(body, "$.totalRecords")).longValue()).isEqualTo(5L);
        assertThat(((Number) JsonPath.read(body, "$.pendingApprovals")).longValue()).isEqualTo(2L);
        assertThat((String) JsonPath.read(body, "$.generatedAt")).isNotBlank();

        List<Map<String, Object>> modules = JsonPath.read(body, "$.modules");
        assertThat(modules).extracting(m -> m.get("moduleName")).containsExactly(CUTI, PLAIN);
        Map<String, Object> cuti = modules.get(0);
        assertThat(cuti.get("label")).isEqualTo("Cuti Dashboard");
        assertThat(cuti.get("tableName")).isEqualTo("app_" + CUTI);
        assertThat(cuti.get("workflowEnabled")).isEqualTo(true);
        assertThat(cuti.get("softDelete")).isEqualTo(true);
        assertThat(((Number) cuti.get("recordCount")).longValue()).isEqualTo(3L);
        assertThat(((Number) cuti.get("pendingApprovals")).longValue()).isEqualTo(2L);
        Map<String, Object> plain = modules.get(1);
        assertThat(plain.get("label")).isEqualTo("Laporan Biasa");
        assertThat(plain.get("workflowEnabled")).isEqualTo(false);
        assertThat(((Number) plain.get("recordCount")).longValue()).isEqualTo(2L);
        assertThat(((Number) plain.get("pendingApprovals")).longValue()).isEqualTo(0L);

        List<Map<String, Object>> pending = JsonPath.read(body, "$.pendingByModule");
        assertThat(pending).hasSize(1);
        assertThat(pending.get(0).get("moduleName")).isEqualTo(CUTI);
        assertThat(((Number) pending.get(0).get("total")).longValue()).isEqualTo(2L);
        List<Map<String, Object>> byStatus = JsonPath.read(body, "$.pendingByModule[0].byStatus");
        assertThat(byStatus).extracting(s -> s.get("status")).containsExactly("DRAFT", "PENDING_REVIEW");
        assertThat(byStatus).extracting(s -> ((Number) s.get("count")).longValue()).containsExactly(1L, 1L);

        List<Map<String, Object>> activity = JsonPath.read(body, "$.recentActivity");
        assertThat(activity).isNotEmpty().hasSizeLessThanOrEqualTo(12);
        List<Long> ids = new ArrayList<>();
        for (Map<String, Object> entry : activity) {
            assertThat(entry.keySet()).contains(
                    "id", "moduleName", "recordId", "action", "performedBy", "oldData", "newData",
                    "ipAddress", "createdAt");
            assertThat(entry.get("moduleName")).isIn(CUTI, PLAIN);
            ids.add(((Number) entry.get("id")).longValue());
        }
        // Newest first: audit ids strictly decrease.
        for (int i = 1; i < ids.size(); i++) {
            assertThat(ids.get(i)).isLessThan(ids.get(i - 1));
        }
        assertThat(activity).extracting(e -> e.get("action"))
                .contains("CREATE", "UPDATE", "DELETE", "WORKFLOW_TRANSITION");
        assertThat(activity).anySatisfy(entry -> {
            if ("WORKFLOW_TRANSITION".equals(entry.get("action"))) {
                Map<String, Object> newData = (Map<String, Object>) entry.get("newData");
                assertThat(newData.get("workflow_status")).isIn("PENDING_REVIEW", "APPROVED");
            }
        });
        assertThat(activity).anySatisfy(entry -> {
            if ("DELETE".equals(entry.get("action"))) {
                assertThat(((Number) entry.get("recordId")).longValue()).isEqualTo(cutiDeletedId);
                assertThat(entry.get("performedBy")).isEqualTo("admin");
            }
        });
    }

    @Test
    @Order(4)
    void dashboardForLimitedUserOnlyCoversReadableModules() throws Exception {
        HttpResponse<String> response = json("GET", "/api/sys/dashboard-stats", null, viewerToken);
        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
        String body = response.body();

        assertThat((Boolean) JsonPath.read(body, "$.superAdmin")).isFalse();
        assertThat((Integer) JsonPath.read(body, "$.moduleCount")).isEqualTo(1);
        assertThat(((Number) JsonPath.read(body, "$.totalRecords")).longValue()).isEqualTo(3L);
        assertThat(((Number) JsonPath.read(body, "$.pendingApprovals")).longValue()).isEqualTo(2L);
        assertThat((List<String>) JsonPath.read(body, "$.modules[*].moduleName")).containsExactly(CUTI);
        assertThat((List<String>) JsonPath.read(body, "$.pendingByModule[*].moduleName")).containsExactly(CUTI);
        List<String> activityModules = JsonPath.read(body, "$.recentActivity[*].moduleName");
        assertThat(activityModules).isNotEmpty();
        assertThat(activityModules).allMatch(CUTI::equals);
    }

    @Test
    @Order(5)
    void dashboardForUserWithoutReadPermissionsIsEmpty() throws Exception {
        HttpResponse<String> response = json("GET", "/api/sys/dashboard-stats", null, nobodyToken);
        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
        String body = response.body();
        assertThat((Boolean) JsonPath.read(body, "$.superAdmin")).isFalse();
        assertThat((Integer) JsonPath.read(body, "$.moduleCount")).isEqualTo(0);
        assertThat(((Number) JsonPath.read(body, "$.totalRecords")).longValue()).isEqualTo(0L);
        assertThat(((Number) JsonPath.read(body, "$.pendingApprovals")).longValue()).isEqualTo(0L);
        assertThat((List<Object>) JsonPath.read(body, "$.modules")).isEmpty();
        assertThat((List<Object>) JsonPath.read(body, "$.pendingByModule")).isEmpty();
        assertThat((List<Object>) JsonPath.read(body, "$.recentActivity")).isEmpty();
    }

    @Test
    @Order(6)
    void csvExportIncludesBomHeadersQuotedUtf8ValuesAndExcludesDeletedRows() throws Exception {
        HttpResponse<byte[]> response = bytes("GET", "/api/data/" + CUTI + "/export?format=csv", adminToken);
        assertThat(response.statusCode()).isEqualTo(200);

        String contentType = response.headers().firstValue("Content-Type").orElse("");
        assertThat(contentType).contains("text/csv");
        assertThat(contentType.toLowerCase()).contains("utf-8");
        String disposition = response.headers().firstValue("Content-Disposition").orElse("");
        assertThat(disposition).matches("attachment; filename=\"dash_cuti_uji_[0-9]{8}-[0-9]{6}\\.csv\"");
        assertThat(response.headers().firstValue("X-Export-Row-Count").orElse("")).isEqualTo("3");

        byte[] raw = response.body();
        assertThat(raw).hasSizeGreaterThan(3);
        assertThat(raw[0]).isEqualTo((byte) 0xEF);
        assertThat(raw[1]).isEqualTo((byte) 0xBB);
        assertThat(raw[2]).isEqualTo((byte) 0xBF);

        String text = new String(Arrays.copyOfRange(raw, 3, raw.length), StandardCharsets.UTF_8);
        assertThat(text).endsWith("\r\n");
        // UTF-8 multi-byte characters survive the round trip.
        assertThat(text).contains("— café");
        assertThat(text).contains("\"Cuti, keluarga \"\"rapat\"\"\nSambungan baris — café\"");
        assertThat(text).contains("\"Ahmad \"\"Bob\"\" Rahman, Jr.\"");

        List<List<String>> rows = parseCsv(text);
        assertThat(rows).hasSize(4);
        assertThat(rows.get(0)).containsExactly(
                "ID", "Nama", "Catatan", "Jumlah", "Kadar", "Aktif", "Butir",
                "Workflow status", "Workflow remarks", "Created at", "Updated at");
        for (List<String> row : rows) {
            assertThat(row).hasSize(rows.get(0).size());
        }

        Map<String, List<String>> byId = new LinkedHashMap<>();
        for (List<String> row : rows.subList(1, rows.size())) {
            byId.put(row.get(0), row);
        }
        assertThat(byId.keySet()).containsExactly(
                String.valueOf(cutiApprovedId), String.valueOf(cutiPendingId), String.valueOf(cutiDraftId));
        assertThat(byId).doesNotContainKey(String.valueOf(cutiDeletedId));

        List<String> draftRow = byId.get(String.valueOf(cutiDraftId));
        assertThat(draftRow.get(1)).isEqualTo("Ahmad \"Bob\" Rahman, Jr.");
        assertThat(draftRow.get(2)).isEqualTo("Cuti, keluarga \"rapat\"\nSambungan baris — café");
        assertThat(draftRow.get(3)).isEqualTo("3");
        assertThat(new BigDecimal(draftRow.get(4))).isEqualByComparingTo("12.5");
        assertThat(draftRow.get(5)).isEqualTo("true");
        JsonNode butir = objectMapper.readTree(draftRow.get(6));
        assertThat(butir.get("sebab").stringValue()).isEqualTo("keluarga");
        assertThat(butir.get("bil").intValue()).isEqualTo(2);
        assertThat(draftRow.get(7)).isEqualTo("DRAFT");
        assertThat(draftRow.get(8)).isEmpty();
        assertThat(draftRow.get(9)).matches("[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9:.]+Z");
        assertThat(draftRow.get(10)).matches("[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9:.]+Z");

        assertThat(byId.get(String.valueOf(cutiPendingId)).get(7)).isEqualTo("PENDING_REVIEW");
        assertThat(byId.get(String.valueOf(cutiPendingId)).get(5)).isEqualTo("false");
        assertThat(byId.get(String.valueOf(cutiApprovedId)).get(7)).isEqualTo("APPROVED");

        // Omitting format still defaults to CSV.
        HttpResponse<byte[]> defaulted = bytes("GET", "/api/data/" + CUTI + "/export", adminToken);
        assertThat(defaulted.statusCode()).isEqualTo(200);
        assertThat(defaulted.body()[0]).isEqualTo((byte) 0xEF);
    }

    @Test
    @Order(7)
    void csvExportAppliesSearchSortAndFiltersLikeTheListEndpoint() throws Exception {
        // Keyword search + default order (newest first).
        assertThat(exportIds(CUTI + "/export?format=csv&q=Siti", adminToken))
                .containsExactly(cutiApprovedId, cutiPendingId);

        // Explicit sort overrides the default order; tie-break remains id asc.
        assertThat(exportIds(CUTI + "/export?format=csv&q=Siti&sort=nama,asc", adminToken))
                .containsExactly(cutiPendingId, cutiApprovedId);

        // Typed filters: boolean, range and combined keyword + filter.
        assertThat(exportIds(CUTI + "/export?format=csv&filter%5Baktif%5D=true", adminToken))
                .containsExactly(cutiApprovedId, cutiDraftId);
        assertThat(exportIds(CUTI + "/export?format=csv&filter%5Bjumlah%5D%5Bgte%5D=2", adminToken))
                .containsExactly(cutiApprovedId, cutiDraftId);
        assertThat(exportIds(CUTI + "/export?format=csv&q=Siti&filter%5Bjumlah%5D=2", adminToken))
                .containsExactly(cutiApprovedId);
        // No match still returns the header row with zero data rows.
        HttpResponse<byte[]> none = bytes("GET", "/api/data/" + CUTI + "/export?format=csv&q=TiadaPadanan", adminToken);
        assertThat(none.statusCode()).isEqualTo(200);
        assertThat(none.headers().firstValue("X-Export-Row-Count").orElse("")).isEqualTo("0");
        String noneText = new String(Arrays.copyOfRange(none.body(), 3, none.body().length), StandardCharsets.UTF_8);
        assertThat(parseCsv(noneText)).hasSize(1);

        // Module without a workflow omits workflow columns and exports its rows.
        HttpResponse<byte[]> plain = bytes("GET", "/api/data/" + PLAIN + "/export?format=csv", adminToken);
        assertThat(plain.statusCode()).isEqualTo(200);
        String plainText = new String(Arrays.copyOfRange(plain.body(), 3, plain.body().length), StandardCharsets.UTF_8);
        List<List<String>> plainRows = parseCsv(plainText);
        assertThat(plainRows).hasSize(3);
        assertThat(plainRows.get(0)).containsExactly("ID", "Tajuk", "Nota", "Created at", "Updated at");
        assertThat(plainRows.subList(1, 3)).extracting(r -> r.get(1))
                .containsExactly("Laporan Tahunan", "Laporan Bulanan");
    }

    @Test
    @Order(8)
    void csvExportRejectsUnsupportedParametersAndFormats() throws Exception {
        for (String path : List.of(
                "/api/data/" + CUTI + "/export?format=csv&size=1",
                "/api/data/" + CUTI + "/export?format=csv&page=0",
                "/api/data/" + CUTI + "/export?format=pdf",
                "/api/data/" + CUTI + "/export?format=xlsx",
                "/api/data/" + CUTI + "/export?format=",
                "/api/data/" + CUTI + "/export?format=csv&foo=bar",
                "/api/data/" + CUTI + "/export?format=csv&sort=missing,asc",
                "/api/data/" + CUTI + "/export?format=csv&format=csv")) {
            HttpResponse<String> response = json("GET", path, null, adminToken);
            assertThat(response.statusCode()).as(path + " -> " + response.body()).isEqualTo(400);
            assertThat(response.headers().firstValue("Content-Type").orElse("")).contains("problem+json");
            List<String> errors = JsonPath.read(response.body(), "$.errors");
            assertThat(errors).as(path).isNotEmpty();
        }

        HttpResponse<String> pdf = json("GET", "/api/data/" + CUTI + "/export?format=pdf", null, adminToken);
        List<String> errors = JsonPath.read(pdf.body(), "$.errors");
        assertThat(errors.get(0)).contains("format").contains("csv");

        // List endpoint still rejects format as an unknown parameter.
        HttpResponse<String> listFormat = json("GET", "/api/data/" + CUTI + "?format=csv", null, adminToken);
        assertThat(listFormat.statusCode()).isEqualTo(400);
        assertThat((String) JsonPath.read(listFormat.body(), "$.errors[0]")).contains("unknown query parameter");
    }

    @Test
    @Order(9)
    void csvExportHonoursReadPermissionAndModuleLookup() throws Exception {
        HttpResponse<byte[]> viewerCuti = bytes("GET", "/api/data/" + CUTI + "/export?format=csv", viewerToken);
        assertThat(viewerCuti.statusCode()).isEqualTo(200);
        assertThat(viewerCuti.headers().firstValue("X-Export-Row-Count").orElse("")).isEqualTo("3");
        assertThat(exportIds(CUTI + "/export?format=csv&sort=id,asc", viewerToken))
                .containsExactly(cutiDraftId, cutiPendingId, cutiApprovedId);

        HttpResponse<String> viewerPlain = json("GET", "/api/data/" + PLAIN + "/export?format=csv", null, viewerToken);
        assertThat(viewerPlain.statusCode()).isEqualTo(403);
        assertThat(viewerPlain.headers().firstValue("Content-Type").orElse("")).contains("problem+json");
        assertThat((String) JsonPath.read(viewerPlain.body(), "$.title")).isEqualTo("Forbidden");

        HttpResponse<String> nobodyExport = json("GET", "/api/data/" + CUTI + "/export?format=csv", null, nobodyToken);
        assertThat(nobodyExport.statusCode()).isEqualTo(403);

        HttpResponse<String> missing = json("GET", "/api/data/no_such_module/export?format=csv", null, adminToken);
        assertThat(missing.statusCode()).isEqualTo(404);
        assertThat(missing.headers().firstValue("Content-Type").orElse("")).contains("problem+json");
    }

    // ------------------------------------------------------------------ helpers

    private HttpResponse<String> transition(long id, String action) throws Exception {
        return json("POST", "/api/data/" + CUTI + "/" + id + "/transition",
                "{\"action\":\"" + action + "\"}", adminToken);
    }

    private long createRecord(String moduleName, Map<String, Object> payload) throws Exception {
        HttpResponse<String> created = json("POST", "/api/data/" + moduleName,
                objectMapper.writeValueAsString(payload), adminToken);
        assertThat(created.statusCode()).as(created.body()).isEqualTo(201);
        return ((Number) JsonPath.read(created.body(), "$.id")).longValue();
    }

    private List<Long> exportIds(String pathAndQuery, String token) throws Exception {
        String path = pathAndQuery.startsWith("/") ? pathAndQuery : "/api/data/" + pathAndQuery;
        HttpResponse<byte[]> response = bytes("GET", path, token);
        assertThat(response.statusCode()).as(new String(response.body(), StandardCharsets.UTF_8)).isEqualTo(200);
        byte[] raw = response.body();
        assertThat(raw[0]).isEqualTo((byte) 0xEF);
        String text = new String(Arrays.copyOfRange(raw, 3, raw.length), StandardCharsets.UTF_8);
        List<List<String>> rows = parseCsv(text);
        List<Long> ids = new ArrayList<>();
        for (List<String> row : rows.subList(1, rows.size())) {
            ids.add(Long.parseLong(row.get(0)));
        }
        assertThat(response.headers().firstValue("X-Export-Row-Count").orElse(""))
                .isEqualTo(String.valueOf(ids.size()));
        return ids;
    }

    /** Minimal RFC 4180 parser (comma separator, double-quote escaping, embedded CRLF/LF). */
    private static List<List<String>> parseCsv(String text) {
        List<List<String>> rows = new ArrayList<>();
        List<String> row = new ArrayList<>();
        StringBuilder cell = new StringBuilder();
        boolean inQuotes = false;
        int i = 0;
        while (i < text.length()) {
            char c = text.charAt(i);
            if (inQuotes) {
                if (c == '"') {
                    if (i + 1 < text.length() && text.charAt(i + 1) == '"') {
                        cell.append('"');
                        i += 2;
                        continue;
                    }
                    inQuotes = false;
                } else {
                    cell.append(c);
                }
                i++;
                continue;
            }
            if (c == '"' && cell.isEmpty()) {
                inQuotes = true;
            } else if (c == ',') {
                row.add(cell.toString());
                cell.setLength(0);
            } else if (c == '\r' && i + 1 < text.length() && text.charAt(i + 1) == '\n') {
                row.add(cell.toString());
                cell.setLength(0);
                rows.add(row);
                row = new ArrayList<>();
                i++;
            } else if (c == '\n') {
                row.add(cell.toString());
                cell.setLength(0);
                rows.add(row);
                row = new ArrayList<>();
            } else {
                cell.append(c);
            }
            i++;
        }
        if (!cell.isEmpty() || !row.isEmpty()) {
            row.add(cell.toString());
            rows.add(row);
        }
        return rows;
    }

    private void createUser(String username, String roleCode) {
        UUID userId = jdbcTemplate.queryForObject("""
                insert into _sys_users (username, password_hash, full_name, email, active)
                values (?, ?, ?, ?, true)
                returning id
                """, UUID.class, username, passwordEncoder.encode(USER_PASSWORD),
                username, username + "@example.test");
        jdbcTemplate.update("""
                insert into _sys_user_roles (user_id, role_id)
                select ?, id from _sys_roles where role_code = ?
                """, userId, roleCode);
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

    private HttpResponse<byte[]> bytes(String method, String path, String token) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(baseUrl + path))
                .timeout(Duration.ofSeconds(30));
        if (token != null) {
            builder.header("Authorization", "Bearer " + token);
        }
        builder.method(method, HttpRequest.BodyPublishers.noBody());
        return http.send(builder.build(), HttpResponse.BodyHandlers.ofByteArray());
    }
}
