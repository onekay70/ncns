package io.nocode.framework.metadata;

import io.nocode.framework.metadata.BlueprintBundle.ImportResult;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

/**
 * Blueprint bundle API for App Studio.
 *
 * <ul>
 *   <li>{@code GET  /api/sys/export-blueprints} downloads every module blueprint, including
 *       fields, relations and approval workflows, as one JSON attachment.</li>
 *   <li>{@code POST /api/sys/import-blueprints} imports a bundle and synchronises all
 *       {@code app_*} tables through the same validated path as a single-module save.</li>
 * </ul>
 *
 * <p>Both endpoints live under {@code /api/sys/**}, so they require a SUPER_ADMIN token.
 * Errors use the RFC 9457 responses from {@link MetadataExceptionHandler} (400 with an
 * {@code errors} array for invalid bundles, 409 for additive-schema conflicts, 422 when
 * PostgreSQL rejects a schema change).
 */
@RestController
@RequestMapping(path = "/api/sys", produces = MediaType.APPLICATION_JSON_VALUE)
public class BlueprintBundleController {

    private static final MediaType JSON_UTF8 = MediaType.parseMediaType("application/json;charset=UTF-8");

    private static final DateTimeFormatter FILE_TIMESTAMP =
            DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss").withZone(ZoneOffset.UTC);

    private final BlueprintBundleService bundleService;

    private final ObjectMapper objectMapper;

    public BlueprintBundleController(BlueprintBundleService bundleService, ObjectMapper objectMapper) {
        this.bundleService = bundleService;
        this.objectMapper = objectMapper;
    }

    @GetMapping(path = "/export-blueprints", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<byte[]> exportBlueprints() {
        BlueprintBundle bundle = bundleService.exportBundle();
        byte[] body;
        try {
            body = objectMapper.writerWithDefaultPrettyPrinter().writeValueAsBytes(bundle);
        } catch (JacksonException ex) {
            throw new IllegalStateException("Blueprint bundle could not be serialized", ex);
        }
        String filename = "blueprints_" + FILE_TIMESTAMP.format(Instant.now()) + ".json";
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(JSON_UTF8);
        headers.setContentDisposition(ContentDisposition.attachment()
                .filename(filename, StandardCharsets.UTF_8)
                .build());
        headers.setContentLength(body.length);
        headers.setCacheControl(CacheControl.noStore());
        headers.set("X-Content-Type-Options", "nosniff");
        headers.set("X-Blueprint-Module-Count", Integer.toString(bundle.modules().size()));
        return new ResponseEntity<>(body, headers, HttpStatus.OK);
    }

    @PostMapping(path = "/import-blueprints", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ImportResult importBlueprints(@RequestBody BlueprintBundle bundle) {
        return bundleService.importBundle(bundle);
    }
}
