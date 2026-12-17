package io.nocode.framework.storage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.jayway.jsonpath.JsonPath;
import io.nocode.framework.testsupport.TestAuth;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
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
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * End-to-end coverage for relation dropdown lookups ({@code GET /api/data/{module}/lookup}),
 * {@code relationDisplayField} metadata, {@code file}/{@code image} columns and the
 * {@code /api/files} upload/download API.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class RelationAndFileIntegrationTest {

    private static final Path DATA_DIRECTORY =
            Path.of("target/test-data/relation-file-" + UUID.randomUUID()).toAbsolutePath();

    private static final Path UPLOAD_DIRECTORY = DATA_DIRECTORY.resolve("uploads");

    private static final String VENDOR_MODULE = "vendor_pilihan_uji";

    private static final String CONTRACT_MODULE = "kontrak_uji";

    private static final String INVALID_MODULE = "kontrak_salah_uji";

    private static final String VENDOR_BLUEPRINT = """
            {
              "moduleName": "vendor_pilihan_uji",
              "label": "Vendor Pilihan Uji",
              "softDelete": true,
              "fields": [
                {"name": "nama", "label": "Nama", "type": "string", "maxLength": 100},
                {"name": "kode", "label": "Kode", "type": "string", "maxLength": 40},
                {"name": "nama_badan", "label": "Nama Badan", "type": "string", "maxLength": 100},
                {"name": "urutan", "label": "Urutan", "type": "integer"}
              ]
            }
            """;

    private static final String CONTRACT_BLUEPRINT = """
            {
              "moduleName": "kontrak_uji",
              "label": "Kontrak Uji",
              "softDelete": true,
              "fields": [
                {"name": "judul", "label": "Judul", "type": "string", "required": true, "maxLength": 120},
                {"name": "vendor_id", "label": "Vendor", "type": "relation", "relationModule": "vendor_pilihan_uji",
                 "relationDisplayField": "nama_badan"},
                {"name": "dokumen", "label": "Dokumen", "type": "file"},
                {"name": "foto", "label": "Foto", "type": "image"}
              ]
            }
            """;

    @DynamicPropertySource
    static void configure(DynamicPropertyRegistry registry) {
        registry.add("spring.boot.admin.client.enabled", () -> "false");
        registry.add("spring.thymeleaf.check-template-location", () -> "false");
        registry.add("app.database.embedded.data-dir", DATA_DIRECTORY::toString);
        registry.add("app.database.embedded.port", () -> "0");
        registry.add("app.storage.upload-dir", UPLOAD_DIRECTORY::toString);
    }

    @Autowired
    private Environment environment;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @Autowired
    private FileStorageService storageService;

    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .build();

    private String baseUrl;

    private String adminToken;

    @BeforeAll
    void createModules() throws Exception {
        int port = Integer.parseInt(environment.getProperty("local.server.port"));
        baseUrl = "http://127.0.0.1:" + port;
        adminToken = TestAuth.adminToken(baseUrl, http);
        assertThat(json("POST", "/api/sys/modules", VENDOR_BLUEPRINT, adminToken).statusCode())
                .isEqualTo(201);
        HttpResponse<byte[]> contract = json("POST", "/api/sys/modules", CONTRACT_BLUEPRINT, adminToken);
        assertThat(contract.statusCode()).as(text(contract)).isEqualTo(201);
    }

    @AfterAll
    void dropModules() {
        jdbcTemplate.execute("drop table if exists app_" + CONTRACT_MODULE);
        jdbcTemplate.execute("drop table if exists app_" + VENDOR_MODULE);
        jdbcTemplate.execute("drop table if exists app_" + INVALID_MODULE);
        jdbcTemplate.update("delete from _sys_modules where module_key in (?, ?, ?)",
                CONTRACT_MODULE, VENDOR_MODULE, INVALID_MODULE);
    }

    @Test
    @Order(1)
    void lookupReturnsActiveLabelsWithDefaultAndExplicitDisplayFields() throws Exception {
        long alphaId = createVendor("""
                {"nama": "Alpha Jaya", "kode": "V-01", "nama_badan": "PT Alpha Jaya", "urutan": 3}
                """);
        long betaId = createVendor("""
                {"kode": "V-02", "nama_badan": "PT Beta Kosong", "urutan": 2}
                """);
        long gammaId = createVendor("""
                {"nama": "Gamma Sentosa", "kode": "V-03", "nama_badan": "PT Gamma Sentosa", "urutan": 1}
                """);
        long deletedId = createVendor("""
                {"nama": "Delta Hapus", "kode": "V-04", "nama_badan": "PT Delta Hapus"}
                """);
        assertThat(json("DELETE", "/api/data/" + VENDOR_MODULE + "/" + deletedId, null, adminToken)
                .statusCode()).isEqualTo(204);

        // Default display field prefers "nama" (preferred names list) and falls back to "#id".
        HttpResponse<byte[]> lookup = json("GET", "/api/data/" + VENDOR_MODULE + "/lookup", null, adminToken);
        assertThat(lookup.statusCode()).as(text(lookup)).isEqualTo(200);
        assertThat(contentType(lookup)).contains("application/json");
        assertThat(ids(lookup)).containsExactly(alphaId, betaId, gammaId);
        assertThat(labels(lookup)).containsExactly("Alpha Jaya", "#" + betaId, "Gamma Sentosa");

        // Explicit display field overrides the default. Blank values also fall back to "#id".
        HttpResponse<byte[]> byBadan = json("GET",
                "/api/data/" + VENDOR_MODULE + "/lookup?displayField=nama_badan", null, adminToken);
        assertThat(byBadan.statusCode()).as(text(byBadan)).isEqualTo(200);
        assertThat(labels(byBadan)).containsExactly(
                "PT Alpha Jaya", "PT Beta Kosong", "PT Gamma Sentosa");

        HttpResponse<byte[]> byKode = json("GET",
                "/api/data/" + VENDOR_MODULE + "/lookup?displayField=kode", null, adminToken);
        assertThat(byKode.statusCode()).as(text(byKode)).isEqualTo(200);
        assertThat(labels(byKode)).containsExactly("V-01", "V-02", "V-03");

        // Limit is honoured and validated.
        HttpResponse<byte[]> limited = json("GET",
                "/api/data/" + VENDOR_MODULE + "/lookup?limit=2", null, adminToken);
        assertThat(limited.statusCode()).as(text(limited)).isEqualTo(200);
        assertThat(ids(limited)).containsExactly(alphaId, betaId);

        assertValidationError(json("GET",
                "/api/data/" + VENDOR_MODULE + "/lookup?displayField=urutan", null, adminToken),
                "displayField: field 'urutan' must be a string or text field");
        assertValidationError(json("GET",
                "/api/data/" + VENDOR_MODULE + "/lookup?displayField=tidak_ada", null, adminToken),
                "displayField: field 'tidak_ada' is not defined");
        assertValidationError(json("GET",
                "/api/data/" + VENDOR_MODULE + "/lookup?limit=0", null, adminToken),
                "limit: must be an integer between 1 and 1000");
        assertValidationError(json("GET",
                "/api/data/" + VENDOR_MODULE + "/lookup?limit=1001", null, adminToken),
                "limit: must be an integer between 1 and 1000");
        assertValidationError(json("GET",
                "/api/data/" + VENDOR_MODULE + "/lookup?limit=abc", null, adminToken),
                "limit: must be an integer between 1 and 1000");

        // Lookup requires a valid token and READ permission on the target module.
        assertThat(json("GET", "/api/data/" + VENDOR_MODULE + "/lookup", null, null).statusCode())
                .isEqualTo(401);

        String roleCode = "LOOKUP_VIEWER";
        String username = "lookup_viewer";
        try {
            jdbcTemplate.update(
                    "insert into _sys_roles (role_code, role_name) values (?, 'Lookup Viewer')", roleCode);
            UUID userId = jdbcTemplate.queryForObject("""
                    insert into _sys_users (username, password_hash, full_name, email, active)
                    values (?, ?, 'Lookup Viewer', 'lookup@example.test', true)
                    returning id
                    """, UUID.class, username, passwordEncoder.encode("lookup-pass-123"));
            jdbcTemplate.update("""
                    insert into _sys_user_roles (user_id, role_id)
                    select ?, id from _sys_roles where role_code = ?
                    """, userId, roleCode);
            String viewerToken = TestAuth.login(baseUrl, http, username, "lookup-pass-123");

            assertThat(json("GET", "/api/data/" + VENDOR_MODULE + "/lookup", null, viewerToken)
                    .statusCode()).isEqualTo(403);

            jdbcTemplate.update("""
                    insert into _sys_module_permissions
                        (role_code, module_name, can_create, can_read, can_update, can_delete)
                    values (?, ?, false, true, false, false)
                    """, roleCode, VENDOR_MODULE);
            assertThat(json("GET", "/api/data/" + VENDOR_MODULE + "/lookup", null, viewerToken)
                    .statusCode()).isEqualTo(200);
        } finally {
            jdbcTemplate.update("delete from _sys_module_permissions where role_code = ?", roleCode);
            jdbcTemplate.update("delete from _sys_roles where role_code = ?", roleCode);
            jdbcTemplate.update("delete from _sys_users where username = ?", username);
        }
    }

    @Test
    @Order(2)
    void relationDisplayFieldIsValidatedStoredAndUpdatable() throws Exception {
        // Unknown display field on the target module is rejected at deploy time.
        String unknown = CONTRACT_BLUEPRINT
                .replace("\"moduleName\": \"kontrak_uji\"", "\"moduleName\": \"" + INVALID_MODULE + "\"")
                .replace("\"relationDisplayField\": \"nama_badan\"", "\"relationDisplayField\": \"tidak_ada\"");
        assertThat(json("POST", "/api/sys/modules", unknown, adminToken).statusCode()).isEqualTo(400);
        HttpResponse<byte[]> missingField = json("POST", "/api/sys/modules", unknown, adminToken);
        assertThat(text(missingField)).contains(
                "fields[1].relationDisplayField: field 'tidak_ada' does not exist in module '"
                        + VENDOR_MODULE + "'");

        // A non-text target field is rejected as well.
        String nonText = unknown.replace("\"tidak_ada\"", "\"urutan\"");
        HttpResponse<byte[]> nonTextResponse = json("POST", "/api/sys/modules", nonText, adminToken);
        assertThat(nonTextResponse.statusCode()).isEqualTo(400);
        assertThat(text(nonTextResponse)).contains(
                "fields[1].relationDisplayField: field 'urutan' in module '" + VENDOR_MODULE
                        + "' must be a string or text field");
        assertThat(jdbcTemplate.queryForObject(
                "select count(*) from _sys_modules where module_key = ?", Integer.class, INVALID_MODULE))
                .isZero();

        // The deployed schema exposes the stored display field.
        HttpResponse<byte[]> schema = json("GET", "/api/sys/modules/" + CONTRACT_MODULE, null, adminToken);
        assertThat(schema.statusCode()).as(text(schema)).isEqualTo(200);
        List<String> displayFields = JsonPath.read(text(schema), "$.fields[?(@.name == 'vendor_id')].relationDisplayField");
        assertThat(displayFields).containsExactly("nama_badan");

        // Changing relationDisplayField on an existing relation field is allowed in place.
        String changed = CONTRACT_BLUEPRINT.replace(
                "\"relationDisplayField\": \"nama_badan\"", "\"relationDisplayField\": \"kode\"");
        HttpResponse<byte[]> updated = json("POST", "/api/sys/modules", changed, adminToken);
        assertThat(updated.statusCode()).as(text(updated)).isEqualTo(200);
        HttpResponse<byte[]> schemaAfter = json("GET", "/api/sys/modules/" + CONTRACT_MODULE, null, adminToken);
        assertThat((List<String>) JsonPath.read(text(schemaAfter),
                "$.fields[?(@.name == 'vendor_id')].relationDisplayField")).containsExactly("kode");

        // Updating to an invalid display field is rejected and leaves the stored value intact.
        String invalidUpdate = changed.replace("\"relationDisplayField\": \"kode\"",
                "\"relationDisplayField\": \"tidak_ada\"");
        assertThat(json("POST", "/api/sys/modules", invalidUpdate, adminToken).statusCode()).isEqualTo(400);
        HttpResponse<byte[]> schemaStill = json("GET", "/api/sys/modules/" + CONTRACT_MODULE, null, adminToken);
        assertThat((List<String>) JsonPath.read(text(schemaStill),
                "$.fields[?(@.name == 'vendor_id')].relationDisplayField")).containsExactly("kode");

        // Restore the original blueprint for the remaining tests.
        HttpResponse<byte[]> restored = json("POST", "/api/sys/modules", CONTRACT_BLUEPRINT, adminToken);
        assertThat(restored.statusCode()).as(text(restored)).isEqualTo(200);
    }

    @Test
    @Order(3)
    void fileAndImageColumnsStoreValidatedReferences() throws Exception {
        for (String column : List.of("dokumen", "foto")) {
            Map<String, Object> info = jdbcTemplate.queryForMap("""
                    select data_type, character_maximum_length
                    from information_schema.columns
                    where table_schema = current_schema()
                      and table_name = 'app_kontrak_uji'
                      and column_name = ?
                    """, column);
            assertThat(info.get("data_type")).isEqualTo("character varying");
            assertThat(((Number) info.get("character_maximum_length")).intValue()).isEqualTo(500);
        }

        long vendorId = createVendor("{\"nama\": \"Vendor Kontrak\"}");
        String validRef = "/api/files/123e4567-e89b-12d3-a456-426614174000-dokumen.pdf";

        for (String bad : List.of("not-a-reference", "../etc/passwd", "/api/files/not-a-uuid.pdf",
                "/api/files/123e4567-e89b-12d3-a456-426614174000-../secret.pdf")) {
            HttpResponse<byte[]> invalid = json("POST", "/api/data/" + CONTRACT_MODULE, """
                    {"judul": "Kontrak", "dokumen": "%s"}
                    """.formatted(bad), adminToken);
            assertValidationError(invalid, "must be an uploaded file reference");
        }
        assertValidationError(json("POST", "/api/data/" + CONTRACT_MODULE, """
                {"judul": "Kontrak", "foto": 123}
                """, adminToken), "must be a JSON string containing an uploaded file reference");

        String imageRef = "/api/files/123e4567-e89b-12d3-a456-426614174001-foto.png";
        HttpResponse<byte[]> created = json("POST", "/api/data/" + CONTRACT_MODULE, """
                {"judul": "Kontrak Alpha", "vendor_id": %d, "dokumen": "%s", "foto": "%s"}
                """.formatted(vendorId, validRef, imageRef), adminToken);
        assertThat(created.statusCode()).as(text(created)).isEqualTo(201);
        assertThat(string(created, "$.dokumen")).isEqualTo(validRef);
        assertThat(string(created, "$.foto")).isEqualTo(imageRef);
        assertThat(string(created, "$.judul")).isEqualTo("Kontrak Alpha");

        long id = number(created, "$.id");
        HttpResponse<byte[]> fetched = json("GET", "/api/data/" + CONTRACT_MODULE + "/" + id, null, adminToken);
        assertThat(fetched.statusCode()).isEqualTo(200);
        assertThat(string(fetched, "$.dokumen")).isEqualTo(validRef);
        assertThat(string(fetched, "$.foto")).isEqualTo(imageRef);

        // File columns filter like text columns.
        HttpResponse<byte[]> filtered = json("GET",
                "/api/data/" + CONTRACT_MODULE + "?filter%5Bdokumen%5D%5Beq%5D="
                        + URLEncoder.encode(validRef, StandardCharsets.UTF_8), null, adminToken);
        assertThat(filtered.statusCode()).as(text(filtered)).isEqualTo(200);
        assertThat(((Number) JsonPath.read(text(filtered), "$.totalElements")).longValue()).isEqualTo(1);
    }

    @Test
    @Order(4)
    void uploadAndDownloadEnforceAuthTypesSizeAndSafeNames() throws Exception {
        byte[] pdf = "%PDF-1.4\n1 0 obj\n<<>>\nendobj\ntrailer\n<<>>\n%%EOF\n"
                .getBytes(StandardCharsets.UTF_8);
        byte[] png = new byte[]{(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A, 0, 0, 0, 0};

        // Both endpoints require a bearer token.
        assertThat(upload("laporan.pdf", "application/pdf", pdf, null).statusCode()).isEqualTo(401);
        assertThat(request("GET", "/api/files/123e4567-e89b-12d3-a456-426614174000-laporan.pdf",
                null, null, null).statusCode()).isEqualTo(401);

        // Valid PDF upload: 201 with Location and UUID-prefixed filename on disk.
        HttpResponse<byte[]> uploaded = upload("laporan.pdf", "application/pdf", pdf, adminToken);
        assertThat(uploaded.statusCode()).as(text(uploaded)).isEqualTo(201);
        String storedName = string(uploaded, "$.filename");
        String url = string(uploaded, "$.url");
        assertThat(storedName).matches(
                "^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}-laporan\\.pdf$");
        assertThat(url).isEqualTo("/api/files/" + storedName);
        assertThat(header(uploaded, "Location")).isEqualTo(url);
        assertThat(string(uploaded, "$.originalFilename")).isEqualTo("laporan.pdf");
        assertThat(string(uploaded, "$.contentType")).isEqualTo("application/pdf");
        assertThat(((Number) JsonPath.read(text(uploaded), "$.size")).longValue()).isEqualTo(pdf.length);
        assertThat(Files.exists(UPLOAD_DIRECTORY.resolve(storedName))).isTrue();
        assertThat(storageService.uploadDir()).isEqualTo(UPLOAD_DIRECTORY.toAbsolutePath().normalize());

        // Download streams identical bytes inline with cache headers.
        HttpResponse<byte[]> downloaded = request("GET", url, null, null, adminToken);
        assertThat(downloaded.statusCode()).as(text(downloaded)).isEqualTo(200);
        assertThat(downloaded.body()).isEqualTo(pdf);
        assertThat(contentType(downloaded)).isEqualTo("application/pdf");
        assertThat(header(downloaded, "Content-Disposition")).contains("inline").contains("laporan.pdf");
        assertThat(header(downloaded, "Cache-Control")).contains("private").contains("max-age=3600");

        // The uploaded reference can be saved in a file field and read back.
        HttpResponse<byte[]> contract = json("POST", "/api/data/" + CONTRACT_MODULE, """
                {"judul": "Kontrak Berkas", "dokumen": "%s"}
                """.formatted(url), adminToken);
        assertThat(contract.statusCode()).as(text(contract)).isEqualTo(201);
        assertThat(string(contract, "$.dokumen")).isEqualTo(url);
        long contractId = number(contract, "$.id");

        // Unsupported characters are sanitized; extension and UUID prefix are kept.
        HttpResponse<byte[]> sanitized = upload("Laporan Q1 (final).pdf", "application/pdf", pdf, adminToken);
        assertThat(sanitized.statusCode()).as(text(sanitized)).isEqualTo(201);
        assertThat(string(sanitized, "$.filename"))
                .matches("^[0-9a-f-]{36}-Laporan_Q1__final_\\.pdf$");
        assertThat(string(sanitized, "$.originalFilename")).isEqualTo("Laporan_Q1__final_.pdf");

        // PNG/image upload and octet-stream content type are accepted.
        HttpResponse<byte[]> image = upload("foto.png", "image/png", png, adminToken);
        assertThat(image.statusCode()).as(text(image)).isEqualTo(201);
        assertThat(string(image, "$.contentType")).isEqualTo("image/png");
        HttpResponse<byte[]> imageDownloaded = request("GET", string(image, "$.url"), null, null, adminToken);
        assertThat(imageDownloaded.statusCode()).isEqualTo(200);
        assertThat(imageDownloaded.body()).isEqualTo(png);
        assertThat(contentType(imageDownloaded)).isEqualTo("image/png");

        HttpResponse<byte[]> octet = upload("dok.pdf", "application/octet-stream", pdf, adminToken);
        assertThat(octet.statusCode()).as(text(octet)).isEqualTo(201);

        // Extension allowlist and MIME/extension agreement.
        HttpResponse<byte[]> exe = upload("virus.exe", "application/octet-stream", pdf, adminToken);
        assertThat(exe.statusCode()).isEqualTo(400);
        assertThat(problemTitle(exe)).isEqualTo("Unsupported file type");
        HttpResponse<byte[]> mismatch = upload("dokumen.pdf", "text/plain", pdf, adminToken);
        assertThat(mismatch.statusCode()).isEqualTo(400);
        assertThat(problemTitle(mismatch)).isEqualTo("Invalid file type");
        assertThat(contentType(mismatch)).contains("application/problem+json");

        // Missing part and empty file are rejected with 400.
        String boundary = "----test" + UUID.randomUUID().toString().replace("-", "");
        HttpResponse<byte[]> missingPart = request("POST", "/api/files/upload",
                multipart(boundary, "other", "laporan.pdf", "application/pdf", pdf),
                "multipart/form-data; boundary=" + boundary, adminToken);
        assertThat(missingPart.statusCode()).as(text(missingPart)).isEqualTo(400);
        assertThat(problemTitle(missingPart)).isEqualTo("Invalid upload");

        HttpResponse<byte[]> empty = upload("kosong.pdf", "application/pdf", new byte[0], adminToken);
        assertThat(empty.statusCode()).as(text(empty)).isEqualTo(400);
        assertThat(problemTitle(empty)).isEqualTo("Invalid upload");

        // Files above 10 MB are rejected with 413.
        byte[] tooLarge = new byte[(int) FileStorageService.MAX_FILE_SIZE_BYTES + 1];
        HttpResponse<byte[]> oversized = upload("besar.pdf", "application/pdf", tooLarge, adminToken);
        assertThat(oversized.statusCode()).as(text(oversized)).isEqualTo(413);
        assertThat(problemTitle(oversized)).isEqualTo("File too large");
        assertThat(text(oversized)).contains("10 MB");

        // Unknown or unsafe names return 404.
        for (String missing : List.of(
                "00000000-0000-0000-0000-000000000000-tidak-ada.pdf",
                "not-a-file.pdf",
                "123e4567-e89b-12d3-a456-426614174000-a..pdf")) {
            HttpResponse<byte[]> notFound = request("GET", "/api/files/" + missing, null, null, adminToken);
            assertThat(notFound.statusCode()).as(missing).isEqualTo(404);
            assertThat(problemTitle(notFound)).isEqualTo("File not found");
        }

        // Update with null clears a file reference.
        HttpResponse<byte[]> cleared = json("PUT", "/api/data/" + CONTRACT_MODULE + "/" + contractId, """
                {"judul": "Kontrak Berkas", "dokumen": null}
                """, adminToken);
        assertThat(cleared.statusCode()).as(text(cleared)).isEqualTo(200);
        assertThat((Object) JsonPath.read(text(cleared), "$.dokumen")).isNull();
    }

    @Test
    @Order(5)
    void fileStorageServiceValidatesNamesAndSizeDirectly() {
        assertThat(FileReferences.isValid("/api/files/123e4567-e89b-12d3-a456-426614174000-a.pdf")).isTrue();
        assertThat(FileReferences.isValid("/api/files/not-a-uuid-a.pdf")).isFalse();
        assertThat(FileReferences.isValid("/api/files/123e4567-e89b-12d3-a456-426614174000-a..pdf")).isFalse();
        assertThat(FileReferences.isValid("123e4567-e89b-12d3-a456-426614174000-a.pdf")).isFalse();
        assertThat(FileReferences.isValidFilename("123e4567-e89b-12d3-a456-426614174000-../a.pdf")).isFalse();

        assertThat(FileStorageService.sanitizeOriginalName("../../etc/passwd")).isEqualTo("passwd");
        assertThat(FileStorageService.sanitizeOriginalName("C:\\\\Users\\\\a\\\\laporan final.pdf"))
                .isEqualTo("laporan_final.pdf");
        assertThat(FileStorageService.sanitizeOriginalName("..hidden.pdf")).isEqualTo("hidden.pdf");
        assertThat(FileStorageService.sanitizeOriginalName("   ")).isEqualTo("file");
        String longName = "a".repeat(200) + ".pdf";
        String sanitized = FileStorageService.sanitizeOriginalName(longName);
        assertThat(sanitized).hasSizeLessThanOrEqualTo(120).endsWith(".pdf");
        assertThat(FileStorageService.extensionOf("Laporan.PDF")).isEqualTo("pdf");
        assertThat(FileStorageService.extensionOf("noext")).isEmpty();

        byte[] tooLarge = new byte[(int) FileStorageService.MAX_FILE_SIZE_BYTES + 1];
        MockMultipartFile oversized =
                new MockMultipartFile("file", "besar.pdf", "application/pdf", tooLarge);
        assertThatThrownBy(() -> storageService.store(oversized))
                .isInstanceOf(FileStorageException.class)
                .satisfies(ex -> {
                    FileStorageException storageEx = (FileStorageException) ex;
                    assertThat(storageEx.status()).isEqualTo(HttpStatus.PAYLOAD_TOO_LARGE);
                    assertThat(storageEx.title()).isEqualTo("File too large");
                });

        MockMultipartFile empty = new MockMultipartFile("file", "kosong.pdf", "application/pdf", new byte[0]);
        assertThatThrownBy(() -> storageService.store(empty))
                .isInstanceOf(FileStorageException.class)
                .satisfies(ex -> assertThat(((FileStorageException) ex).status())
                        .isEqualTo(HttpStatus.BAD_REQUEST));
    }

    private long createVendor(String body) throws Exception {
        HttpResponse<byte[]> created = json("POST", "/api/data/" + VENDOR_MODULE, body, adminToken);
        assertThat(created.statusCode()).as(text(created)).isEqualTo(201);
        return number(created, "$.id");
    }

    private HttpResponse<byte[]> upload(String filename, String contentType, byte[] bytes, String token)
            throws Exception {
        String boundary = "----test" + UUID.randomUUID().toString().replace("-", "");
        return request("POST", "/api/files/upload",
                multipart(boundary, "file", filename, contentType, bytes),
                "multipart/form-data; boundary=" + boundary, token);
    }

    private static byte[] multipart(
            String boundary, String partName, String filename, String contentType, byte[] bytes)
            throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(("--" + boundary + "\r\n").getBytes(StandardCharsets.UTF_8));
        out.write(("Content-Disposition: form-data; name=\"" + partName + "\"; filename=\""
                + filename + "\"\r\n").getBytes(StandardCharsets.UTF_8));
        out.write(("Content-Type: " + contentType + "\r\n\r\n").getBytes(StandardCharsets.UTF_8));
        out.write(bytes);
        out.write(("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));
        return out.toByteArray();
    }

    private HttpResponse<byte[]> json(String method, String path, String body, String token) throws Exception {
        return request(method, path, body == null ? null : body.getBytes(StandardCharsets.UTF_8),
                body == null ? null : "application/json", token);
    }

    private HttpResponse<byte[]> request(
            String method, String path, byte[] body, String contentType, String token) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(baseUrl + path))
                .timeout(Duration.ofSeconds(60));
        if (token != null) {
            builder.header("Authorization", "Bearer " + token);
        }
        if (contentType != null) {
            builder.header("Content-Type", contentType);
        }
        if (body == null) {
            builder.method(method, HttpRequest.BodyPublishers.noBody());
        } else {
            builder.method(method, HttpRequest.BodyPublishers.ofByteArray(body));
        }
        return http.send(builder.build(), HttpResponse.BodyHandlers.ofByteArray());
    }

    private static void assertValidationError(HttpResponse<byte[]> response, String expectedPart) {
        assertThat(response.statusCode()).as(text(response)).isEqualTo(400);
        assertThat(contentType(response)).contains("application/problem+json");
        List<String> errors = JsonPath.read(text(response), "$.errors");
        assertThat(errors).as(text(response)).anyMatch(error -> error.contains(expectedPart));
    }

    private static List<Long> ids(HttpResponse<byte[]> response) {
        List<Number> values = JsonPath.read(text(response), "$[*].id");
        return values.stream().map(Number::longValue).toList();
    }

    private static List<String> labels(HttpResponse<byte[]> response) {
        return JsonPath.read(text(response), "$[*].label");
    }

    private static String text(HttpResponse<byte[]> response) {
        return new String(response.body(), StandardCharsets.UTF_8);
    }

    private static String contentType(HttpResponse<byte[]> response) {
        return response.headers().firstValue("Content-Type").orElse("");
    }

    private static String header(HttpResponse<byte[]> response, String name) {
        return response.headers().firstValue(name).orElse(null);
    }

    private static String problemTitle(HttpResponse<byte[]> response) {
        return JsonPath.read(text(response), "$.title");
    }

    private static long number(HttpResponse<byte[]> response, String path) {
        Number value = JsonPath.read(text(response), path);
        return value.longValue();
    }

    private static String string(HttpResponse<byte[]> response, String path) {
        return JsonPath.read(text(response), path);
    }
}
