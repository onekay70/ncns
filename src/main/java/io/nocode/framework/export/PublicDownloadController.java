package io.nocode.framework.export;

import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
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
 * TEMPORARY unauthenticated downloads for the workspace preview.
 *
 * <p>{@code GET /public-download/zip} serves the project root {@code framework-nocode.zip}
 * and {@code GET /public-download/jar} serves the executable Spring Boot jar built in
 * {@code target/}. Both endpoints are permitted without authentication in
 * {@code SecurityConfig} and only exist while {@code app.public-download.enabled=true}
 * (default true in {@code application.properties}, overridable with
 * {@code PUBLIC_DOWNLOAD_ENABLED=false}).
 *
 * <p>Remove this controller, its entry in {@code SecurityConfig} and the
 * {@code app.public-download.*} properties once the downloads are no longer needed.
 * Do not deploy with this enabled.
 */
@RestController
@RequestMapping("/public-download")
@ConditionalOnProperty(prefix = "app.public-download", name = "enabled", havingValue = "true")
public class PublicDownloadController {

    private static final Logger log = LoggerFactory.getLogger(PublicDownloadController.class);

    public static final String ZIP_FILE_NAME = "framework-nocode.zip";

    private static final MediaType ZIP = MediaType.parseMediaType("application/zip");

    private static final MediaType JAR = MediaType.parseMediaType("application/java-archive");

    private final Path root;

    private final Path jarPath;

    public PublicDownloadController(
            @Value("${app.public-download.root:}") String configuredRoot,
            @Value("${app.public-download.jar:}") String configuredJar) {
        String rootValue = configuredRoot == null || configuredRoot.isBlank()
                ? System.getProperty("user.dir", "")
                : configuredRoot;
        this.root = Path.of(rootValue).toAbsolutePath().normalize();
        this.jarPath = configuredJar == null || configuredJar.isBlank()
                ? null
                : Path.of(configuredJar).toAbsolutePath().normalize();
    }

    @GetMapping(path = "/zip")
    public ResponseEntity<Resource> downloadZip() throws IOException {
        Path zip = root.resolve(ZIP_FILE_NAME).normalize();
        if (!zip.startsWith(root) || !Files.isRegularFile(zip)) {
            throw new MissingArtifactException(ZIP_FILE_NAME,
                    "The source archive is not available yet. Generate it with GET /api/sys/export-source "
                            + "(SUPER_ADMIN) or check that " + zip + " exists.");
        }
        return attachment(zip, ZIP, ZIP_FILE_NAME);
    }

    @GetMapping(path = "/jar")
    public ResponseEntity<Resource> downloadJar() throws IOException {
        Path jar = resolveJar();
        if (jar == null) {
            throw new MissingArtifactException("no-code-framework-*.jar",
                    "No built jar was found in " + root.resolve("target")
                            + ". Build it with ./mvnw -DskipTests package.");
        }
        return attachment(jar, JAR, jar.getFileName().toString());
    }

    private Path resolveJar() throws IOException {
        if (jarPath != null) {
            return Files.isRegularFile(jarPath) ? jarPath : null;
        }
        Path target = root.resolve("target");
        if (!Files.isDirectory(target)) {
            return null;
        }
        List<Path> candidates = new ArrayList<>();
        try (Stream<Path> stream = Files.list(target)) {
            stream.filter(Files::isRegularFile)
                    .filter(path -> {
                        String name = path.getFileName().toString();
                        return name.endsWith(".jar")
                                && !name.endsWith("-sources.jar")
                                && !name.endsWith("-javadoc.jar")
                                && !name.endsWith(".jar.original")
                                && !name.startsWith("original-");
                    })
                    .forEach(candidates::add);
        }
        return candidates.stream()
                .max(Comparator.comparing(PublicDownloadController::lastModified)
                        .thenComparing(path -> path.getFileName().toString()))
                .orElse(null);
    }

    private static FileTime lastModified(Path path) {
        try {
            return Files.getLastModifiedTime(path);
        } catch (IOException ex) {
            return FileTime.fromMillis(0);
        }
    }

    private static ResponseEntity<Resource> attachment(Path file, MediaType mediaType, String filename)
            throws IOException {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(mediaType);
        headers.setContentDisposition(ContentDisposition.attachment()
                .filename(filename, StandardCharsets.UTF_8)
                .build());
        headers.setContentLength(Files.size(file));
        headers.setCacheControl(CacheControl.noStore());
        headers.set("X-Content-Type-Options", "nosniff");
        return new ResponseEntity<>(new FileSystemResource(file), headers, HttpStatus.OK);
    }

    @ExceptionHandler(MissingArtifactException.class)
    public ResponseEntity<ProblemDetail> handleMissing(MissingArtifactException ex, HttpServletRequest request) {
        log.info("Public download unavailable: {}", ex.getMessage());
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, ex.getMessage());
        problem.setTitle("Download not available");
        problem.setInstance(URI.create(request.getRequestURI()));
        return ResponseEntity.status(HttpStatus.NOT_FOUND).body(problem);
    }

    /** Raised when the requested download file has not been generated or built yet. */
    static class MissingArtifactException extends IOException {
        MissingArtifactException(String artifact, String message) {
            super(message);
            this.artifact = artifact;
        }

        private final String artifact;

        String artifact() {
            return artifact;
        }
    }
}
