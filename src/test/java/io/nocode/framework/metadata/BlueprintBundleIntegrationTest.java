package io.nocode.framework.metadata;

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
class BlueprintBundleIntegrationTest {

    private static final Path DATA_DIRECTORY =
            Path.of("target/test-data/blueprint-bundle-" + UUID.randomUUID()).toAbsolutePath();

    private static final String PARENT = "bundle_pekerja";

    private static final String CHILD = "bundle_permohonan";

    private static final String TARGET = "bundle_sasaran";

    private static final String DEPENDENT = "bundle_anak";

    private static final String VIEWER_ROLE = "BUNDLE_VIEWER";

    private static final String VIEWER_USER = "bundle_viewer";

    private static final String USER_PASSWORD = "bundle-pass-123";

    private static final String PARENT_BLUEPRINT = """
            {
              "moduleName": "bundle_pekerja",
              "label": "Pekerja Kontrak",
              "softDelete": true,
              "fields": [
                {"name": "nama", "label": "Nama Penuh", "type": "string", "required": true, "maxLength": 120},
                {"name": "gred", "label": "Gred", "type": "string", "maxLength": 20, "defaultValue": "N41",
                 "options": ["N41", {"value": "N44", "label": "N44 Kanan"}]},
                {"name": "aktif", "label": "Aktif", "type": "boolean", "defaultValue": true}
              ]
            }
            """;

    private static final String CHILD_BLUEPRINT = """
            {
              "moduleName": "bundle_permohonan",
              "label": "Permohonan Cuti",
              "softDelete": false,
              "fields": [
                {"name": "tajuk", "label": "Tajuk", "type": "string", "required": true, "maxLength": 160},
                {"name": "jumlah_hari", "label": "Jumlah Hari", "type": "integer"},
                {"name": "pekerja_id", "label": "Pekerja", "type": "relation", "required": true,
                 "relationModule": "bundle_pekerja", "relationDisplayField": "nama"},
                {"name": "butiran", "label": "Butiran", "type": "jsonb"}
              ],
              "workflow": {
                "initialStatus": "DRAFT",
                "transitions": [
                  {"action": "SUBMIT", "label": "Hantar", "from": "DRAFT", "to": "PENDING_REVIEW",
                   "allowedRoles": ["SUPER_ADMIN", "BUNDLE_VIEWER"]},
                  {"action": "APPROVE", "label": "Luluskan", "from": "PENDING_REVIEW", "to": "APPROVED",
                   "allowedRoles": ["SUPER_ADMIN"], "requireRemarks": true}
                ]
              }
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

    private String exportedBundle;

    private long parentRecordId;

    private long childRecordId;

    @BeforeAll
    void setUp() throws Exception {
        int port = Integer.parseInt(environment.getProperty("local.server.port"));
        baseUrl = "http://127.0.0.1:" + port;
        adminToken = TestAuth.adminToken(baseUrl, http);

        jdbcTemplate.update("insert into _sys_roles (role_code, role_name) values (?, 'Bundle Viewer')", VIEWER_ROLE);
        createUser(VIEWER_USER, VIEWER_ROLE);
        viewerToken = TestAuth.login(baseUrl, http, VIEWER_USER, USER_PASSWORD);
    }

    @AfterAll
    void tearDown() {
        jdbcTemplate.execute("drop table if exists app_" + PARENT + " cascade");
        jdbcTemplate.execute("drop table if exists app_" + CHILD + " cascade");
        jdbcTemplate.execute("drop table if exists app_" + TARGET + " cascade");
        jdbcTemplate.execute("drop table if exists app_" + DEPENDENT + " cascade");
        jdbcTemplate.execute("drop table if exists app_bundle_baru_awal cascade");
        jdbcTemplate.execute("drop table if exists app_bundle_bentrok cascade");
        jdbcTemplate.execute("drop table if exists app_bundle_baru_sebelum cascade");
        jdbcTemplate.update("delete from _sys_modules where module_key in (?, ?, ?)", PARENT, CHILD, TARGET);
        jdbcTemplate.update("delete from _sys_roles where role_code = ?", VIEWER_ROLE);
        jdbcTemplate.update("delete from _sys_users where username = ?", VIEWER_USER);
    }

    @Test
    @Order(1)
    void exportAndImportRequireSuperAdmin() throws Exception {
        HttpResponse<byte[]> export = bytes("GET", "/api/sys/export-blueprints", null);
        assertThat(export.statusCode()).isEqualTo(401);

        HttpResponse<String> importNoToken = json("POST", "/api/sys/import-blueprints", "{\"modules\":[]}", null);
        assertThat(importNoToken.statusCode()).isEqualTo(401);

        HttpResponse<byte[]> viewerExport = bytes("GET", "/api/sys/export-blueprints", viewerToken);
        assertThat(viewerExport.statusCode()).isEqualTo(403);

        HttpResponse<String> viewerImport = json("POST", "/api/sys/import-blueprints", "{\"modules\":[]}", viewerToken);
        assertThat(viewerImport.statusCode()).isEqualTo(403);
    }

    @Test
    @Order(2)
    void emptyDatabaseExportsEmptyBundleAsDownloadableAttachment() throws Exception {
        HttpResponse<byte[]> response = bytes("GET", "/api/sys/export-blueprints", adminToken);
        assertThat(response.statusCode()).isEqualTo(200);
        String body = new String(response.body(), StandardCharsets.UTF_8);

        assertThat(response.headers().firstValue("Content-Type").orElse("")).contains("application/json");
        String disposition = response.headers().firstValue("Content-Disposition").orElse("");
        assertThat(disposition).contains("attachment");
        assertThat(disposition).containsPattern("blueprints_\\d{8}-\\d{6}\\.json");
        assertThat(response.headers().firstValue("Cache-Control").orElse("")).contains("no-store");
        assertThat(response.headers().firstValue("X-Content-Type-Options").orElse("")).isEqualTo("nosniff");
        assertThat(response.headers().firstValue("X-Blueprint-Module-Count").orElse("")).isEqualTo("0");

        JsonNode root = objectMapper.readTree(body);
        assertThat(root.get("format").stringValue()).isEqualTo(BlueprintBundle.FORMAT);
        assertThat(root.get("version").intValue()).isEqualTo(BlueprintBundle.CURRENT_VERSION);
        assertThat(root.get("exportedAt").stringValue()).isNotBlank();
        assertThat(root.get("modules").isArray()).isTrue();
        assertThat(root.get("modules").size()).isZero();
    }

    @Test
    @Order(3)
    void exportIncludesFieldsRelationsAndWorkflowWithoutPhysicalNames() throws Exception {
        HttpResponse<String> parent = json("POST", "/api/sys/modules", PARENT_BLUEPRINT, adminToken);
        assertThat(parent.statusCode()).as(parent.body()).isEqualTo(201);
        HttpResponse<String> child = json("POST", "/api/sys/modules", CHILD_BLUEPRINT, adminToken);
        assertThat(child.statusCode()).as(child.body()).isEqualTo(201);

        HttpResponse<byte[]> response = bytes("GET", "/api/sys/export-blueprints", adminToken);
        assertThat(response.statusCode()).isEqualTo(200);
        exportedBundle = new String(response.body(), StandardCharsets.UTF_8);

        assertThat(response.headers().firstValue("X-Blueprint-Module-Count").orElse("")).isEqualTo("2");
        JsonNode root = objectMapper.readTree(exportedBundle);
        assertThat(root.get("modules").size()).isEqualTo(2);

        JsonNode parentNode = moduleNode(root, PARENT);
        assertThat(parentNode.get("label").stringValue()).isEqualTo("Pekerja Kontrak");
        assertThat(parentNode.get("softDelete").booleanValue()).isTrue();
        assertThat(parentNode.get("workflow") == null || parentNode.get("workflow").isNull()).isTrue();
        assertThat(parentNode.has("tableName")).isFalse();
        assertThat(parentNode.has("createdAt")).isFalse();
        assertThat(parentNode.has("updatedAt")).isFalse();

        JsonNode gred = fieldNode(parentNode, "gred");
        assertThat(gred.has("columnName")).isFalse();
        assertThat(gred.get("maxLength").intValue()).isEqualTo(20);
        assertThat(gred.get("defaultValue").stringValue()).isEqualTo("N41");
        assertThat(gred.get("options").size()).isEqualTo(2);
        assertThat(gred.get("options").get(1).get("label").stringValue()).isEqualTo("N44 Kanan");
        JsonNode aktif = fieldNode(parentNode, "aktif");
        assertThat(aktif.get("defaultValue").booleanValue()).isTrue();
        assertThat(aktif.get("options") == null || aktif.get("options").isNull()).isTrue();

        JsonNode childNode = moduleNode(root, CHILD);
        assertThat(childNode.get("softDelete").booleanValue()).isFalse();
        JsonNode relation = fieldNode(childNode, "pekerja_id");
        assertThat(relation.get("type").stringValue()).isEqualTo("relation");
        assertThat(relation.get("relationModule").stringValue()).isEqualTo(PARENT);
        assertThat(relation.get("relationDisplayField").stringValue()).isEqualTo("nama");
        assertThat(fieldNode(childNode, "jumlah_hari").get("options") == null
                || fieldNode(childNode, "jumlah_hari").get("options").isNull()).isTrue();

        JsonNode workflow = childNode.get("workflow");
        assertThat(workflow.get("initialStatus").stringValue()).isEqualTo("DRAFT");
        assertThat(workflow.get("transitions").size()).isEqualTo(2);
        JsonNode approve = workflow.get("transitions").get(1);
        assertThat(approve.get("action").stringValue()).isEqualTo("APPROVE");
        assertThat(approve.get("from").stringValue()).isEqualTo("PENDING_REVIEW");
        assertThat(approve.get("to").stringValue()).isEqualTo("APPROVED");
        assertThat(approve.get("requireRemarks").booleanValue()).isTrue();
        assertThat(approve.get("allowedRoles").size()).isEqualTo(1);
        assertThat(approve.get("allowedRoles").get(0).stringValue()).isEqualTo("SUPER_ADMIN");
    }

    @Test
    @Order(4)
    void roundTripIntoEmptyDatabaseRecreatesTablesWorkflowAndKeepsDataOnReimport() throws Exception {
        assertThat(exportedBundle).isNotBlank();

        // Simulate a fresh database: drop the physical tables and metadata created in test 3.
        jdbcTemplate.execute("drop table if exists app_" + CHILD + " cascade");
        jdbcTemplate.execute("drop table if exists app_" + PARENT + " cascade");
        jdbcTemplate.update("delete from _sys_modules where module_key in (?, ?)", PARENT, CHILD);
        assertThat(tableExists("app_" + PARENT)).isFalse();
        assertThat(tableExists("app_" + CHILD)).isFalse();
        assertThat(json("GET", "/api/sys/modules", null, adminToken).body()).isEqualTo("[]");

        HttpResponse<String> imported = json("POST", "/api/sys/import-blueprints", exportedBundle, adminToken);
        assertThat(imported.statusCode()).as(imported.body()).isEqualTo(200);
        assertThat((Integer) JsonPath.read(imported.body(), "$.imported")).isEqualTo(2);
        assertThat((Integer) JsonPath.read(imported.body(), "$.created")).isEqualTo(2);
        assertThat((Integer) JsonPath.read(imported.body(), "$.updated")).isEqualTo(0);
        List<String> actions = JsonPath.read(imported.body(), "$.modules[*].action");
        assertThat(actions).containsExactly("created", "created");
        List<String> names = JsonPath.read(imported.body(), "$.modules[*].moduleName");
        assertThat(names).containsExactlyInAnyOrder(PARENT, CHILD);

        assertThat(tableExists("app_" + PARENT)).isTrue();
        assertThat(tableExists("app_" + CHILD)).isTrue();
        assertThat(columnExists("app_" + CHILD, "pekerja_id")).isTrue();
        assertThat(columnExists("app_" + CHILD, "workflow_status")).isTrue();
        assertThat(columnExists("app_" + CHILD, "workflow_remarks")).isTrue();
        assertThat(columnExists("app_" + PARENT, "gred")).isTrue();

        // Restored metadata keeps relation and workflow definitions.
        JsonNode restored = objectMapper.readTree(json("GET", "/api/sys/modules", null, adminToken).body());
        assertThat(restored.size()).isEqualTo(2);
        JsonNode restoredChild = moduleNodeFromArray(restored, CHILD);
        JsonNode relation = fieldNode(restoredChild, "pekerja_id");
        assertThat(relation.get("relationModule").stringValue()).isEqualTo(PARENT);
        assertThat(relation.get("relationDisplayField").stringValue()).isEqualTo("nama");
        JsonNode workflow = restoredChild.get("workflow");
        assertThat(workflow.get("enabled").booleanValue()).isTrue();
        assertThat(workflow.get("transitions").size()).isEqualTo(2);
        assertThat(workflow.get("transitions").get(0).get("allowedRoles").size()).isEqualTo(2);
        Integer relationRows = jdbcTemplate.queryForObject("""
                select count(*) from _sys_relations r
                join _sys_modules s on s.id = r.source_module_id
                join _sys_modules t on t.id = r.target_module_id
                where s.module_key = ? and t.module_key = ?
                """, Integer.class, CHILD, PARENT);
        assertThat(relationRows).isEqualTo(1);

        // Create records, then re-import the same bundle: schema stays additive and data survives.
        HttpResponse<String> parentRecord = json("POST", "/api/data/" + PARENT,
                "{\"nama\":\"Ali bin Abu\",\"gred\":\"N44\",\"aktif\":true}", adminToken);
        assertThat(parentRecord.statusCode()).as(parentRecord.body()).isEqualTo(201);
        parentRecordId = ((Number) JsonPath.read(parentRecord.body(), "$.id")).longValue();

        HttpResponse<String> childRecord = json("POST", "/api/data/" + CHILD,
                "{\"tajuk\":\"Cuti Tahunan\",\"jumlah_hari\":2,\"pekerja_id\":" + parentRecordId
                        + ",\"butiran\":{\"nota\":\"ujian\"}}", adminToken);
        assertThat(childRecord.statusCode()).as(childRecord.body()).isEqualTo(201);
        childRecordId = ((Number) JsonPath.read(childRecord.body(), "$.id")).longValue();

        HttpResponse<String> reimported = json("POST", "/api/sys/import-blueprints", exportedBundle, adminToken);
        assertThat(reimported.statusCode()).as(reimported.body()).isEqualTo(200);
        assertThat((Integer) JsonPath.read(reimported.body(), "$.imported")).isEqualTo(2);
        assertThat((Integer) JsonPath.read(reimported.body(), "$.created")).isEqualTo(0);
        assertThat((Integer) JsonPath.read(reimported.body(), "$.updated")).isEqualTo(2);

        assertThat(jdbcTemplate.queryForObject(
                "select tajuk from app_" + CHILD + " where id = ?", String.class, childRecordId))
                .isEqualTo("Cuti Tahunan");
        assertThat(jdbcTemplate.queryForObject(
                "select nama from app_" + PARENT + " where id = ?", String.class, parentRecordId))
                .isEqualTo("Ali bin Abu");
        assertThat(jdbcTemplate.queryForObject("select count(*) from _sys_modules", Integer.class)).isEqualTo(2);
    }

    @Test
    @Order(5)
    void importOrdersRelationTargetsFirstAndAppliesUpdatesAdditively() throws Exception {
        // The dependent module is listed first in the bundle; the target does not exist yet.
        String target = """
                {
                  "moduleName": "bundle_sasaran",
                  "label": "Sasaran",
                  "softDelete": false,
                  "fields": [
                    {"name": "tajuk", "label": "Tajuk", "type": "string", "required": true}
                  ]
                }
                """;
        String dependent = """
                {
                  "moduleName": "bundle_anak",
                  "label": "Anak Sasaran",
                  "softDelete": true,
                  "fields": [
                    {"name": "tajuk", "label": "Tajuk Anak", "type": "string", "required": true},
                    {"name": "sasaran_id", "label": "Sasaran", "type": "relation",
                     "relationModule": "bundle_sasaran", "relationDisplayField": "tajuk"}
                  ]
                }
                """;
        String bundle = "{\"format\":\"nocode-blueprint-bundle\",\"version\":1,\"modules\":["
                + dependent + "," + target + "]}";

        HttpResponse<String> imported = json("POST", "/api/sys/import-blueprints", bundle, adminToken);
        assertThat(imported.statusCode()).as(imported.body()).isEqualTo(200);
        assertThat((Integer) JsonPath.read(imported.body(), "$.created")).isEqualTo(2);
        List<String> orderedNames = JsonPath.read(imported.body(), "$.modules[*].moduleName");
        assertThat(orderedNames).containsExactly(TARGET, DEPENDENT);
        assertThat(tableExists("app_" + TARGET)).isTrue();
        assertThat(tableExists("app_" + DEPENDENT)).isTrue();
        Integer relationRows = jdbcTemplate.queryForObject("""
                select count(*) from _sys_relations r
                join _sys_modules s on s.id = r.source_module_id
                join _sys_modules t on t.id = r.target_module_id
                where s.module_key = ? and t.module_key = ?
                """, Integer.class, DEPENDENT, TARGET);
        assertThat(relationRows).isEqualTo(1);

        // Add a new field to the dependent module and re-import.
        String dependentUpdated = dependent.replace(
                "\"fields\": [",
                "\"fields\": [\n    {\"name\": \"catatan\", \"label\": \"Catatan\", \"type\": \"text\", \"maxLength\": 500},");
        String updateBundle = "{\"modules\":[" + dependentUpdated + "," + target + "]}";
        HttpResponse<String> updated = json("POST", "/api/sys/import-blueprints", updateBundle, adminToken);
        assertThat(updated.statusCode()).as(updated.body()).isEqualTo(200);
        assertThat((Integer) JsonPath.read(updated.body(), "$.created")).isEqualTo(0);
        assertThat((Integer) JsonPath.read(updated.body(), "$.updated")).isEqualTo(2);
        assertThat(columnExists("app_" + DEPENDENT, "catatan")).isTrue();
        List<String> updateActions = JsonPath.read(updated.body(), "$.modules[*].action");
        assertThat(updateActions).containsExactly("updated", "updated");
    }

    @Test
    @Order(6)
    void invalidBundlesReturn400WithErrorsAndApplyNothing() throws Exception {
        HttpResponse<String> malformed = json("POST", "/api/sys/import-blueprints", "{\"modules\": [", adminToken);
        assertThat(malformed.statusCode()).isEqualTo(400);
        assertThat(malformed.headers().firstValue("Content-Type").orElse("")).contains("problem+json");
        assertThat((String) JsonPath.read(malformed.body(), "$.title")).isEqualTo("Malformed request body");

        HttpResponse<String> missingModules = json("POST", "/api/sys/import-blueprints", "{}", adminToken);
        assertThat(missingModules.statusCode()).isEqualTo(400);
        assertThat((List<String>) JsonPath.read(missingModules.body(), "$.errors"))
                .anyMatch(error -> error.contains("modules is required"));

        HttpResponse<String> nullEntry = json("POST", "/api/sys/import-blueprints",
                "{\"modules\":[null]}", adminToken);
        assertThat(nullEntry.statusCode()).isEqualTo(400);
        assertThat((List<String>) JsonPath.read(nullEntry.body(), "$.errors"))
                .anyMatch(error -> error.contains("modules[0] must not be null"));

        String invalidModules = """
                {
                  "format": "wrong-bundle",
                  "version": 99,
                  "modules": [
                    {"moduleName": "bundle_rosak", "label": "", "softDelete": true,
                     "fields": [{"name": "a", "label": "A", "type": "tiada"}]},
                    {"moduleName": "bundle_rosak", "label": "Pendua", "softDelete": true,
                     "fields": [{"name": "a", "label": "A", "type": "string"}]}
                  ]
                }
                """;
        HttpResponse<String> invalid = json("POST", "/api/sys/import-blueprints", invalidModules, adminToken);
        assertThat(invalid.statusCode()).isEqualTo(400);
        assertThat((String) JsonPath.read(invalid.body(), "$.title")).isEqualTo("Invalid module blueprint");
        List<String> errors = JsonPath.read(invalid.body(), "$.errors");
        assertThat(errors).anyMatch(error -> error.contains("format: must be"));
        assertThat(errors).anyMatch(error -> error.contains("version: unsupported bundle version 99"));
        assertThat(errors).anyMatch(error -> error.contains("modules[0] (bundle_rosak):"));
        assertThat(errors).anyMatch(error -> error.startsWith("modules[1] (bundle_rosak): duplicate moduleName"));
        assertThat(tableExists("app_bundle_rosak")).isFalse();
        assertThat(moduleRegistered("bundle_rosak")).isFalse();

        // Valid module followed by a module whose relation target is missing: validation happens
        // before any DDL, so neither module is created.
        String missingTarget = """
                {
                  "modules": [
                    {"moduleName": "bundle_tidak_jadi", "label": "Tidak Jadi", "softDelete": true,
                     "fields": [{"name": "tajuk", "label": "Tajuk", "type": "string"}]},
                    {"moduleName": "bundle_yatim", "label": "Yatim", "softDelete": true,
                     "fields": [
                       {"name": "tajuk", "label": "Tajuk", "type": "string"},
                       {"name": "ibu_id", "label": "Ibu", "type": "relation", "relationModule": "hantu_modul"}
                     ]}
                  ]
                }
                """;
        HttpResponse<String> unresolved = json("POST", "/api/sys/import-blueprints", missingTarget, adminToken);
        assertThat(unresolved.statusCode()).isEqualTo(400);
        List<String> unresolvedErrors = JsonPath.read(unresolved.body(), "$.errors");
        assertThat(unresolvedErrors).anyMatch(error -> error.contains("bundle_yatim") && error.contains("hantu_modul"));
        assertThat(tableExists("app_bundle_tidak_jadi")).isFalse();
        assertThat(tableExists("app_bundle_yatim")).isFalse();
        assertThat(moduleRegistered("bundle_tidak_jadi")).isFalse();
        assertThat(moduleRegistered("bundle_yatim")).isFalse();
    }

    @Test
    @Order(7)
    void relationCycleBetweenNewModulesIsRejected() throws Exception {
        String cycle = """
                {
                  "modules": [
                    {"moduleName": "bundle_kitar_a", "label": "Kitar A", "softDelete": false,
                     "fields": [
                       {"name": "tajuk", "label": "Tajuk", "type": "string"},
                       {"name": "b_id", "label": "B", "type": "relation", "relationModule": "bundle_kitar_b"}
                     ]},
                    {"moduleName": "bundle_kitar_b", "label": "Kitar B", "softDelete": false,
                     "fields": [
                       {"name": "tajuk", "label": "Tajuk", "type": "string"},
                       {"name": "a_id", "label": "A", "type": "relation", "relationModule": "bundle_kitar_a"}
                     ]}
                  ]
                }
                """;
        HttpResponse<String> response = json("POST", "/api/sys/import-blueprints", cycle, adminToken);
        assertThat(response.statusCode()).isEqualTo(400);
        List<String> errors = JsonPath.read(response.body(), "$.errors");
        assertThat(errors).anyMatch(error -> error.contains("bundle_kitar_a") && error.contains("bundle_kitar_b"));
        assertThat(tableExists("app_bundle_kitar_a")).isFalse();
        assertThat(tableExists("app_bundle_kitar_b")).isFalse();
    }

    @Test
    @Order(8)
    void conflictingTableRollsBackWholeBundle() throws Exception {
        jdbcTemplate.execute("create table app_bundle_bentrok (id bigint primary key)");
        try {
            String bundle = """
                    {
                      "modules": [
                        {"moduleName": "bundle_baru_awal", "label": "Baru Awal", "softDelete": true,
                         "fields": [{"name": "tajuk", "label": "Tajuk", "type": "string"}]},
                        {"moduleName": "bundle_bentrok", "label": "Bentrok", "softDelete": true,
                         "fields": [{"name": "tajuk", "label": "Tajuk", "type": "string"}]}
                      ]
                    }
                    """;
            HttpResponse<String> response = json("POST", "/api/sys/import-blueprints", bundle, adminToken);
            assertThat(response.statusCode()).isEqualTo(409);
            assertThat((String) JsonPath.read(response.body(), "$.title")).isEqualTo("Module schema conflict");
            assertThat(moduleRegistered("bundle_baru_awal")).isFalse();
            assertThat(tableExists("app_bundle_baru_awal")).isFalse();
            assertThat(moduleRegistered("bundle_bentrok")).isFalse();
        } finally {
            jdbcTemplate.execute("drop table if exists app_bundle_bentrok");
        }
    }

    @Test
    @Order(9)
    void destructiveFieldRemovalIsRejectedAndRollsBackWholeBundle() throws Exception {
        String destructiveParent = """
                {
                  "moduleName": "bundle_pekerja",
                  "label": "Pekerja Kontrak",
                  "softDelete": true,
                  "fields": [
                    {"name": "nama", "label": "Nama Penuh", "type": "string", "required": true, "maxLength": 120},
                    {"name": "aktif", "label": "Aktif", "type": "boolean", "defaultValue": true}
                  ]
                }
                """;
        String bundle = "{\"modules\":[{\"moduleName\":\"bundle_baru_sebelum\",\"label\":\"Baru Sebelum\","
                + "\"softDelete\":true,\"fields\":[{\"name\":\"tajuk\",\"label\":\"Tajuk\",\"type\":\"string\"}]},"
                + destructiveParent + "]}";
        HttpResponse<String> response = json("POST", "/api/sys/import-blueprints", bundle, adminToken);
        assertThat(response.statusCode()).isEqualTo(409);
        assertThat((String) JsonPath.read(response.body(), "$.title")).isEqualTo("Module schema conflict");
        assertThat((String) JsonPath.read(response.body(), "$.detail")).contains("gred");
        assertThat(moduleRegistered("bundle_baru_sebelum")).isFalse();
        assertThat(tableExists("app_bundle_baru_sebelum")).isFalse();

        // Existing table, column and data are untouched.
        assertThat(columnExists("app_" + PARENT, "gred")).isTrue();
        assertThat(jdbcTemplate.queryForObject(
                "select gred from app_" + PARENT + " where id = ?", String.class, parentRecordId))
                .isEqualTo("N44");
        assertThat(jdbcTemplate.queryForObject("select count(*) from _sys_fields f "
                + "join _sys_modules m on m.id = f.module_id where m.module_key = ? and f.field_key = 'gred'",
                Integer.class, PARENT)).isEqualTo(1);
    }

    private static JsonNode moduleNode(JsonNode root, String moduleName) {
        return moduleNodeFromArray(root.get("modules"), moduleName);
    }

    private static JsonNode moduleNodeFromArray(JsonNode modules, String moduleName) {
        for (JsonNode module : modules) {
            if (module.has("moduleName") && moduleName.equals(module.get("moduleName").stringValue())) {
                return module;
            }
        }
        throw new AssertionError("Module not found in bundle: " + moduleName);
    }

    private static JsonNode fieldNode(JsonNode module, String fieldName) {
        for (JsonNode field : module.get("fields")) {
            if (field.has("name") && fieldName.equals(field.get("name").stringValue())) {
                return field;
            }
        }
        throw new AssertionError("Field not found: " + fieldName);
    }

    private boolean tableExists(String tableName) {
        Integer count = jdbcTemplate.queryForObject(
                "select count(*) from information_schema.tables where table_schema = current_schema() and table_name = ?",
                Integer.class, tableName);
        return count != null && count > 0;
    }

    private boolean columnExists(String tableName, String columnName) {
        Integer count = jdbcTemplate.queryForObject(
                "select count(*) from information_schema.columns where table_schema = current_schema() "
                        + "and table_name = ? and column_name = ?",
                Integer.class, tableName, columnName);
        return count != null && count > 0;
    }

    private boolean moduleRegistered(String moduleName) {
        Integer count = jdbcTemplate.queryForObject(
                "select count(*) from _sys_modules where module_key = ?", Integer.class, moduleName);
        return count != null && count > 0;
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

    private HttpResponse<String> json(String method, String path, String body, String token) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(baseUrl + path))
                .timeout(Duration.ofSeconds(60));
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
                .timeout(Duration.ofSeconds(60));
        if (token != null) {
            builder.header("Authorization", "Bearer " + token);
        }
        builder.method(method, HttpRequest.BodyPublishers.noBody());
        return http.send(builder.build(), HttpResponse.BodyHandlers.ofByteArray());
    }
}
