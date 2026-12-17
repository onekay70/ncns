package io.nocode.framework.export;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SourceExportServiceTest {

    @TempDir
    Path tempDir;

    @Test
    void archivesSourcesAndSkipsBuildDataGitSecretAndHarnessFiles() throws Exception {
        write("pom.xml", "<project/>");
        write("mvnw", "#!/bin/sh\n");
        write("README.md", "# Demo\n");
        write("AGENTS.md", "# Notes\n");
        write(".mvn/wrapper/maven-wrapper.properties", "distributionUrl=example\n");
        write("src/main/java/demo/App.java", "class App {}\n");
        write("src/main/resources/application.properties", "a=b\n");
        write("src/main/resources/static/index.html", "<html></html>\n");
        write("samples/demo.json", "{}\n");
        write("src/test/java/demo/AppTest.java", "class AppTest {}\n");
        write("src/test/resources/.env.example", "SECRET=\n");

        // Must never be archived:
        write("target/classes/demo/App.class", "bytecode");
        write("src/main/target/generated.txt", "nested build dir named target");
        write(".git/config", "[core]\n");
        write(".git/HEAD", "ref: refs/heads/main\n");
        write("data/pgdata/PG_VERSION", "18\n");
        write("data/pgdata/base/1/123", "db page");
        write("data/uploads/123e4567-e89b-12d3-a456-426614174000-berkas.pdf", "uploaded file");
        write("data/notes.txt", "keep me");
        write("framework-nocode.zip", "stale archive in the project root");
        write(".env", "SECRET=1\n");
        write(".env.local", "SECRET=2\n");
        write("src/main/resources/.env", "SECRET=3\n");
        write(".freecode/preview.sh", "#!/bin/sh\n");
        write(".freecode-source-ready", "1\n");
        write(".DS_Store", "junk");
        write("src/main/java/demo/.DS_Store", "junk");
        write("node_modules/left-pad/index.js", "module.exports = 1;\n");

        // A symlink pointing outside the project must never be followed or archived.
        Path outside = Files.createTempFile("outside-secret", ".txt");
        Files.writeString(outside, "outside secret");
        Files.createSymbolicLink(tempDir.resolve("outside-link.txt"), outside);

        SourceExportService service = new SourceExportService(tempDir.toString());
        byte[] archive = service.createArchive();

        Map<String, String> entries = unzip(archive);
        assertThat(entries.keySet()).containsExactlyInAnyOrder(
                "framework-nocode/pom.xml",
                "framework-nocode/mvnw",
                "framework-nocode/README.md",
                "framework-nocode/AGENTS.md",
                "framework-nocode/.mvn/wrapper/maven-wrapper.properties",
                "framework-nocode/src/main/java/demo/App.java",
                "framework-nocode/src/main/resources/application.properties",
                "framework-nocode/src/main/resources/static/index.html",
                "framework-nocode/samples/demo.json",
                "framework-nocode/src/test/java/demo/AppTest.java",
                "framework-nocode/src/test/resources/.env.example",
                "framework-nocode/data/notes.txt");
        assertThat(entries.get("framework-nocode/src/main/java/demo/App.java")).isEqualTo("class App {}\n");
        assertThat(entries.get("framework-nocode/samples/demo.json")).isEqualTo("{}\n");

        // A nested file that happens to share the archive name is still part of the source.
        write("samples/framework-nocode.zip.txt", "keep");
        assertThat(unzip(new SourceExportService(tempDir.toString()).createArchive()).keySet())
                .contains("framework-nocode/samples/framework-nocode.zip.txt");
    }

    @Test
    void keepsDataFilesOtherThanRuntimeDataDirectories() throws Exception {
        write("pom.xml", "<project/>");
        write("data/pgdata/PG_VERSION", "18\n");
        write("data/uploads/123e4567-e89b-12d3-a456-426614174000-berkas.pdf", "uploaded\n");
        write("data/exports/readme.txt", "kept\n");

        Map<String, String> entries = unzip(new SourceExportService(tempDir.toString()).createArchive());

        assertThat(entries.keySet()).containsExactly(
                "framework-nocode/data/exports/readme.txt",
                "framework-nocode/pom.xml");
    }

    @Test
    void archiveStartsWithTheExpectedFolderAndIsSorted() throws Exception {
        write("pom.xml", "<project/>");
        write("b.txt", "b");
        write("a/z.txt", "z");
        write("a/a.txt", "a");

        byte[] archive = new SourceExportService(tempDir.toString()).createArchive();
        Map<String, String> entries = unzip(archive);

        assertThat(entries.keySet()).containsExactly(
                "framework-nocode/a/a.txt",
                "framework-nocode/a/z.txt",
                "framework-nocode/b.txt",
                "framework-nocode/pom.xml");
        assertThat(archive).startsWith(0x50, 0x4b);
    }

    @Test
    void rejectsDirectoriesThatAreNotTheProjectRoot() throws Exception {
        assertThatThrownBy(() -> new SourceExportService(tempDir.toString()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("pom.xml missing");
        assertThatThrownBy(() -> new SourceExportService(tempDir.resolve("missing").toString()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("does not exist");

        // A pom.xml that is a directory is not a project root either.
        Files.createDirectories(tempDir.resolve("pom.xml"));
        assertThatThrownBy(() -> new SourceExportService(tempDir.toString()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("pom.xml missing");
    }

    private void write(String relative, String content) throws IOException {
        Path file = tempDir.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content, StandardCharsets.UTF_8);
    }

    private static Map<String, String> unzip(byte[] archive) throws IOException {
        Map<String, String> entries = new LinkedHashMap<>();
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(archive), StandardCharsets.UTF_8)) {
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                assertThat(entry.isDirectory()).as("no directory entries: %s", entry.getName()).isFalse();
                entries.put(entry.getName(), new String(zip.readAllBytes(), StandardCharsets.UTF_8));
            }
        }
        return entries;
    }
}
