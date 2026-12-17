package io.nocode.framework.export;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

/**
 * Builds an in-memory zip of the project source tree.
 *
 * <p>Only exists while {@code app.source-export.enabled=true}; see
 * {@link SourceExportController} for the temporary download endpoint.
 *
 * <p>Included: the source tree, Maven wrapper, samples and docs, under a top-level
 * {@value #ARCHIVE_PREFIX} folder. Excluded: build output ({@code target/}), Git metadata
 * ({@code .git/}), local runtime data ({@code data/pgdata/}, {@code data/uploads/}), {@code node_modules/},
 * workspace harness files ({@code .freecode/}, {@code .freecode-source-ready}), dotenv
 * files (except {@code .env.example}), the generated archive itself, and symbolic links.
 */
@Service
@ConditionalOnProperty(prefix = "app.source-export", name = "enabled", havingValue = "true")
public class SourceExportService {

    /** File name used for the download and for the archive kept in the project root. */
    public static final String ARCHIVE_FILE_NAME = "framework-nocode.zip";

    /** Top-level folder inside the archive so unzipping does not scatter files. */
    public static final String ARCHIVE_PREFIX = "framework-nocode/";

    static final int MAX_FILES = 5_000;

    static final long MAX_TOTAL_BYTES = 64L * 1024 * 1024;

    private static final Set<String> EXCLUDED_DIRECTORY_NAMES =
            Set.of("target", ".git", ".freecode", "node_modules");

    private static final Set<String> EXCLUDED_ROOT_FILES =
            Set.of(ARCHIVE_FILE_NAME, ".freecode-source-ready");

    private static final Set<Path> EXCLUDED_DATA_DIRECTORIES = Set.of(
            Path.of("data", "pgdata"),
            Path.of("data", "uploads"));

    private final Path root;

    public SourceExportService(@Value("${app.source-export.root:}") String configuredRoot) {
        this.root = resolveRoot(configuredRoot);
    }

    /** Resolves and sanity-checks the directory that will be archived. */
    static Path resolveRoot(String configuredRoot) {
        Path candidate = configuredRoot == null || configuredRoot.isBlank()
                ? Path.of("").toAbsolutePath()
                : Path.of(configuredRoot.trim()).toAbsolutePath();
        candidate = candidate.normalize();
        if (!Files.isDirectory(candidate)) {
            throw new IllegalStateException(
                    "Source export root does not exist or is not a directory: " + candidate);
        }
        if (!Files.isRegularFile(candidate.resolve("pom.xml"), LinkOption.NOFOLLOW_LINKS)) {
            throw new IllegalStateException(
                    "Source export root does not look like the project directory (pom.xml missing): " + candidate);
        }
        return candidate;
    }

    /** Root directory that will be archived. */
    public Path root() {
        return root;
    }

    /** Creates the zip archive and returns its bytes. */
    public byte[] createArchive() {
        List<Path> files = collectFiles();
        ByteArrayOutputStream buffer = new ByteArrayOutputStream(Math.max(4096, files.size() * 1024));
        long totalBytes = 0;
        try (ZipOutputStream zip = new ZipOutputStream(buffer, StandardCharsets.UTF_8)) {
            for (Path file : files) {
                totalBytes += Files.size(file);
                if (totalBytes > MAX_TOTAL_BYTES) {
                    throw new SourceExportException("The project source is too large to export (limit "
                            + (MAX_TOTAL_BYTES / (1024 * 1024)) + " MB).");
                }
                ZipEntry entry = new ZipEntry(ARCHIVE_PREFIX + relativeName(file));
                entry.setTime(Files.getLastModifiedTime(file).toMillis());
                zip.putNextEntry(entry);
                Files.copy(file, zip);
                zip.closeEntry();
            }
        } catch (IOException ex) {
            throw new SourceExportException("Could not build the source archive.", ex);
        }
        return buffer.toByteArray();
    }

    private List<Path> collectFiles() {
        List<Path> files = new ArrayList<>();
        try {
            Files.walkFileTree(root, new SimpleFileVisitor<>() {

                @Override
                public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                    Path relative = root.relativize(dir);
                    if (relative.getNameCount() == 0) {
                        return FileVisitResult.CONTINUE;
                    }
                    if (EXCLUDED_DIRECTORY_NAMES.contains(dir.getFileName().toString())) {
                        return FileVisitResult.SKIP_SUBTREE;
                    }
                    if (EXCLUDED_DATA_DIRECTORIES.contains(relative)) {
                        return FileVisitResult.SKIP_SUBTREE;
                    }
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                    Path relative = root.relativize(file);
                    // walkFileTree does not follow links, so symbolic links arrive here as non-regular files.
                    if (!attrs.isRegularFile() || Files.isSymbolicLink(file)) {
                        return FileVisitResult.CONTINUE;
                    }
                    if (isExcludedFile(relative)) {
                        return FileVisitResult.CONTINUE;
                    }
                    if (files.size() >= MAX_FILES) {
                        throw new SourceExportException("The project has too many files to export (limit "
                                + MAX_FILES + " files).");
                    }
                    files.add(file);
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFileFailed(Path file, IOException exc) throws IOException {
                    throw exc;
                }
            });
        } catch (IOException ex) {
            throw new SourceExportException("Could not scan the project directory for export.", ex);
        }
        files.sort(Comparator.comparing(this::relativeName));
        return files;
    }

    private boolean isExcludedFile(Path relative) {
        String name = relative.getFileName().toString();
        if (relative.getNameCount() == 1 && EXCLUDED_ROOT_FILES.contains(name)) {
            return true;
        }
        if (name.equals(".DS_Store")) {
            return true;
        }
        // Never ship local secrets, but keep the documented template file.
        return name.equals(".env")
                || (name.startsWith(".env.") && !name.equals(".env.example"));
    }

    private String relativeName(Path file) {
        return root.relativize(file).toString().replace(File.separatorChar, '/');
    }
}
