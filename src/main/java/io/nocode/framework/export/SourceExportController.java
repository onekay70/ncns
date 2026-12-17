package io.nocode.framework.export;

import jakarta.servlet.http.HttpServletRequest;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * TEMPORARY source download for the workspace preview.
 *
 * <p>{@code GET /api/sys/export-source} streams the whole project source as
 * {@code framework-nocode.zip}. It is only registered while
 * {@code app.source-export.enabled=true} (set in {@code application.properties} behind
 * {@code SOURCE_EXPORT_ENABLED} for this workspace). The archive is generated fresh on
 * every request and never includes itself, {@code target/}, {@code .git/},
 * {@code data/pgdata/} or dotenv files.
 *
 * <p>Disable it with {@code SOURCE_EXPORT_ENABLED=false}, or delete this controller, its
 * service and the {@code app.source-export.*} properties once the download is no longer
 * needed. Do not deploy with it enabled.
 */
@RestController
@RequestMapping("/api/sys")
@ConditionalOnProperty(prefix = "app.source-export", name = "enabled", havingValue = "true")
public class SourceExportController {

    private static final Logger log = LoggerFactory.getLogger(SourceExportController.class);

    private static final MediaType ZIP = MediaType.parseMediaType("application/zip");

    private final SourceExportService sourceExportService;

    public SourceExportController(SourceExportService sourceExportService) {
        this.sourceExportService = sourceExportService;
    }

    @GetMapping(path = "/export-source", produces = "application/zip")
    public ResponseEntity<byte[]> exportSource() {
        byte[] archive = sourceExportService.createArchive();
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(ZIP);
        headers.setContentDisposition(ContentDisposition.attachment()
                .filename(SourceExportService.ARCHIVE_FILE_NAME, StandardCharsets.UTF_8)
                .build());
        headers.setContentLength(archive.length);
        headers.setCacheControl(CacheControl.noStore());
        headers.set("X-Content-Type-Options", "nosniff");
        return new ResponseEntity<>(archive, headers, HttpStatus.OK);
    }

    @ExceptionHandler(SourceExportException.class)
    public ResponseEntity<ProblemDetail> handleExportFailure(
            SourceExportException ex,
            HttpServletRequest request) {
        log.warn("Source export failed", ex);
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(
                HttpStatus.INTERNAL_SERVER_ERROR,
                "The source archive could not be created. Check the server log for details.");
        problem.setTitle("Source export failed");
        problem.setInstance(URI.create(request.getRequestURI()));
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body(problem);
    }
}
