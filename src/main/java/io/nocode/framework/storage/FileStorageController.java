package io.nocode.framework.storage;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/**
 * File upload and download API (both endpoints require a bearer token like the rest of
 * {@code /api/**}).
 *
 * <ul>
 *   <li>{@code POST /api/files/upload} (multipart field {@code file}) stores an allowed
 *       file and returns {@code 201} with {@code filename}, {@code originalFilename},
 *       {@code url}, {@code contentType} and {@code size}.</li>
 *   <li>{@code GET /api/files/{filename}} streams a stored file inline with its media type.</li>
 * </ul>
 */
@RestController
@RequestMapping("/api/files")
public class FileStorageController {

    private final FileStorageService storageService;

    public FileStorageController(FileStorageService storageService) {
        this.storageService = storageService;
    }

    @PostMapping(path = "/upload", consumes = MediaType.MULTIPART_FORM_DATA_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<StoredFile> upload(@RequestParam("file") MultipartFile file) {
        StoredFile stored = storageService.store(file);
        return ResponseEntity.created(URI.create(stored.url())).body(stored);
    }

    @GetMapping("/{filename}")
    public ResponseEntity<Resource> download(@PathVariable String filename) {
        FileStorageService.StoredFileContent content = storageService.load(filename);
        ContentDisposition disposition = ContentDisposition.inline()
                .filename(content.filename(), StandardCharsets.UTF_8)
                .build();
        return ResponseEntity.ok()
                .contentType(content.contentType())
                .contentLength(content.size())
                .header(HttpHeaders.CONTENT_DISPOSITION, disposition.toString())
                .header(HttpHeaders.CACHE_CONTROL, "private, max-age=3600")
                .body(new FileSystemResource(content.path()));
    }
}
