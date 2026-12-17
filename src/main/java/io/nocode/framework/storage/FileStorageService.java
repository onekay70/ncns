package io.nocode.framework.storage;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

/**
 * Stores uploaded files on local disk under {@code app.storage.upload-dir}.
 *
 * <p>Only PDF, PNG, JPG/JPEG, DOCX and XLSX are accepted. The declared MIME type must match
 * the file extension (or be omitted / {@code application/octet-stream}), files are capped at
 * 10 MB, and stored names are {@code <uuid>-<sanitized-original-name>} so client paths can
 * never escape the upload directory.
 */
@Service
public class FileStorageService {

    /** Maximum accepted file size: 10 MiB (Spring's {@code 10MB} multipart limit). */
    public static final long MAX_FILE_SIZE_BYTES = 10L * 1024 * 1024;

    private static final int MAX_ORIGINAL_NAME_LENGTH = 120;

    private static final Map<String, MediaType> ALLOWED_TYPES = allowedTypes();

    private static final String DOCX = "application/vnd.openxmlformats-officedocument.wordprocessingml.document";

    private static final String XLSX = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";

    private final Path uploadDir;

    public FileStorageService(@Value("${app.storage.upload-dir:./data/uploads}") String uploadDir) {
        this.uploadDir = Path.of(uploadDir).toAbsolutePath().normalize();
    }

    /** Absolute, normalized directory that holds uploaded files. */
    public Path uploadDir() {
        return uploadDir;
    }

    /** Validates and stores one uploaded file. */
    public StoredFile store(MultipartFile file) {
        if (file == null || file.isEmpty()) {
            throw new FileStorageException(HttpStatus.BAD_REQUEST, "Invalid upload",
                    "Choose a non-empty file to upload.");
        }
        if (file.getSize() > MAX_FILE_SIZE_BYTES) {
            throw new FileStorageException(HttpStatus.PAYLOAD_TOO_LARGE, "File too large",
                    "The maximum upload size is 10 MB.");
        }

        String originalName = sanitizeOriginalName(file.getOriginalFilename());
        String extension = extensionOf(originalName);
        MediaType expectedType = ALLOWED_TYPES.get(extension);
        if (expectedType == null) {
            throw new FileStorageException(HttpStatus.BAD_REQUEST, "Unsupported file type",
                    "Allowed file types are PDF, PNG, JPG, JPEG, DOCX and XLSX.");
        }

        String declaredType = normalizeContentType(file.getContentType());
        if (declaredType != null
                && !"application/octet-stream".equals(declaredType)
                && !expectedType.toString().equals(declaredType)) {
            throw new FileStorageException(HttpStatus.BAD_REQUEST, "Invalid file type",
                    "The uploaded content type '" + declaredType + "' does not match the file extension '."
                            + extension + "'. Allowed types are PDF, PNG, JPG, JPEG, DOCX and XLSX.");
        }

        String filename = UUID.randomUUID() + "-" + originalName;
        try {
            Files.createDirectories(uploadDir);
            Path target = uploadDir.resolve(filename).normalize();
            if (!target.startsWith(uploadDir)) {
                throw new FileStorageException(HttpStatus.BAD_REQUEST, "Invalid upload",
                        "The file name is not allowed.");
            }
            try (InputStream in = file.getInputStream()) {
                Files.copy(in, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException ex) {
            throw new FileStorageException(HttpStatus.INTERNAL_SERVER_ERROR, "Upload failed",
                    "The file could not be stored. Try again.");
        }

        return new StoredFile(
                filename,
                originalName,
                FileReferences.URL_PREFIX + filename,
                expectedType.toString(),
                file.getSize());
    }

    /** Resolves a stored upload for reading, rejecting unknown or unsafe names. */
    public StoredFileContent load(String filename) {
        if (!FileReferences.isValidFilename(filename)) {
            throw notFound();
        }
        Path path = uploadDir.resolve(filename).normalize();
        if (!path.startsWith(uploadDir) || !Files.isRegularFile(path)) {
            throw notFound();
        }
        MediaType contentType = ALLOWED_TYPES.get(extensionOf(filename));
        if (contentType == null) {
            throw notFound();
        }
        try {
            return new StoredFileContent(path, contentType, Files.size(path), filename);
        } catch (IOException ex) {
            throw notFound();
        }
    }

    private static FileStorageException notFound() {
        return new FileStorageException(HttpStatus.NOT_FOUND, "File not found",
                "The requested file does not exist.");
    }

    /** Strips any path, replaces unsafe characters and caps the length while keeping the extension. */
    static String sanitizeOriginalName(String raw) {
        String name = raw == null ? "" : raw.replace('\\', '/');
        int slash = name.lastIndexOf('/');
        if (slash >= 0) {
            name = name.substring(slash + 1);
        }
        name = name.trim().replaceAll("[^A-Za-z0-9._-]", "_");
        name = name.replaceAll("\\.{2,}", ".");
        while (name.startsWith(".")) {
            name = name.substring(1);
        }
        if (name.length() > MAX_ORIGINAL_NAME_LENGTH) {
            int dot = name.lastIndexOf('.');
            String extension = dot > 0 ? name.substring(dot) : "";
            String stem = dot > 0 ? name.substring(0, dot) : name;
            int keep = Math.max(1, MAX_ORIGINAL_NAME_LENGTH - extension.length());
            name = stem.substring(0, Math.min(stem.length(), keep)) + extension;
        }
        if (name.isEmpty()) {
            name = "file";
        }
        return name;
    }

    static String extensionOf(String name) {
        int dot = name.lastIndexOf('.');
        if (dot < 0 || dot == name.length() - 1) {
            return "";
        }
        return name.substring(dot + 1).toLowerCase(Locale.ROOT);
    }

    private static String normalizeContentType(String contentType) {
        if (contentType == null || contentType.isBlank()) {
            return null;
        }
        String base = contentType;
        int semicolon = base.indexOf(';');
        if (semicolon >= 0) {
            base = base.substring(0, semicolon);
        }
        base = base.trim().toLowerCase(Locale.ROOT);
        return base.isEmpty() ? null : base;
    }

    private static Map<String, MediaType> allowedTypes() {
        Map<String, MediaType> types = new LinkedHashMap<>();
        types.put("pdf", MediaType.APPLICATION_PDF);
        types.put("png", MediaType.IMAGE_PNG);
        types.put("jpg", MediaType.IMAGE_JPEG);
        types.put("jpeg", MediaType.IMAGE_JPEG);
        types.put("docx", MediaType.parseMediaType(DOCX));
        types.put("xlsx", MediaType.parseMediaType(XLSX));
        return Collections.unmodifiableMap(types);
    }

    /** Resolved stored file ready to be streamed by the controller. */
    public record StoredFileContent(Path path, MediaType contentType, long size, String filename) {}
}
