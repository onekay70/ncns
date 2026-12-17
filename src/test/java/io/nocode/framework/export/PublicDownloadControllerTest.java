package io.nocode.framework.export;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class PublicDownloadControllerTest {

    @TempDir
    Path tempDir;

    @Test
    void servesZipAndBuiltJarAsAttachmentsWithoutPreparingThem() throws Exception {
        Files.write(tempDir.resolve("framework-nocode.zip"), "zip-bytes".getBytes(StandardCharsets.UTF_8));
        Path target = Files.createDirectories(tempDir.resolve("target"));
        Path oldJar = target.resolve("no-code-framework-0.1.0-SNAPSHOT.jar");
        Files.write(oldJar, "old-jar-bytes".getBytes(StandardCharsets.UTF_8));
        Files.setLastModifiedTime(oldJar, FileTime.from(Instant.parse("2026-01-01T00:00:00Z")));
        Path newJar = target.resolve("no-code-framework-0.2.0.jar");
        Files.write(newJar, "new-jar-bytes".getBytes(StandardCharsets.UTF_8));
        Files.setLastModifiedTime(newJar, FileTime.from(Instant.parse("2026-02-01T00:00:00Z")));
        // Auxiliary jars must never be served.
        Files.writeString(target.resolve("no-code-framework-0.2.0-sources.jar"), "sources", StandardCharsets.UTF_8);
        Files.writeString(target.resolve("no-code-framework-0.1.0-SNAPSHOT.jar.original"), "original", StandardCharsets.UTF_8);

        MockMvc mvc = MockMvcBuilders
                .standaloneSetup(new PublicDownloadController(tempDir.toString(), ""))
                .build();

        MvcResult zip = mvc.perform(get("/public-download/zip"))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Type", containsString("application/zip")))
                .andExpect(header().string("Content-Disposition", containsString("attachment")))
                .andExpect(header().string("Content-Disposition",
                        containsString("filename=\"framework-nocode.zip\"")))
                .andExpect(header().string("Cache-Control", containsString("no-store")))
                .andExpect(header().string("X-Content-Type-Options", "nosniff"))
                .andReturn();
        assertThat(zip.getResponse().getContentAsByteArray())
                .isEqualTo("zip-bytes".getBytes(StandardCharsets.UTF_8));
        assertThat(zip.getResponse().getContentLength()).isEqualTo(9);

        MvcResult jar = mvc.perform(get("/public-download/jar"))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Type", containsString("application/java-archive")))
                .andExpect(header().string("Content-Disposition", containsString("attachment")))
                .andExpect(header().string("Content-Disposition",
                        containsString("filename=\"no-code-framework-0.2.0.jar\"")))
                .andExpect(header().string("Cache-Control", containsString("no-store")))
                .andExpect(header().string("X-Content-Type-Options", "nosniff"))
                .andReturn();
        assertThat(jar.getResponse().getContentAsByteArray())
                .isEqualTo("new-jar-bytes".getBytes(StandardCharsets.UTF_8));
        assertThat(jar.getResponse().getContentLength()).isEqualTo(13);
    }

    @Test
    void returnsNotFoundProblemWhenArtifactsAreMissing() throws Exception {
        Files.createDirectories(tempDir.resolve("target"));
        MockMvc mvc = MockMvcBuilders
                .standaloneSetup(new PublicDownloadController(tempDir.toString(), ""))
                .build();

        mvc.perform(get("/public-download/zip"))
                .andExpect(status().isNotFound())
                .andExpect(header().string("Content-Type", containsString(MediaType.APPLICATION_PROBLEM_JSON_VALUE)))
                .andExpect(jsonPath("$.title").value("Download not available"))
                .andExpect(jsonPath("$.status").value(404))
                .andExpect(jsonPath("$.detail").value(containsString("framework-nocode.zip")));

        mvc.perform(get("/public-download/jar"))
                .andExpect(status().isNotFound())
                .andExpect(header().string("Content-Type", containsString(MediaType.APPLICATION_PROBLEM_JSON_VALUE)))
                .andExpect(jsonPath("$.title").value("Download not available"))
                .andExpect(jsonPath("$.detail").value(containsString("No built jar")));
    }
}
