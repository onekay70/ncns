package io.nocode.framework.export;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class SourceExportControllerTest {

    @TempDir
    Path tempDir;

    @Test
    void servesTheArchiveAsAZipAttachment() throws Exception {
        Files.writeString(tempDir.resolve("pom.xml"), "<project/>", StandardCharsets.UTF_8);
        Path source = tempDir.resolve("src/main/java/demo/App.java");
        Files.createDirectories(source.getParent());
        Files.writeString(source, "class App {}\n", StandardCharsets.UTF_8);
        Files.writeString(tempDir.resolve(SourceExportService.ARCHIVE_FILE_NAME), "old archive", StandardCharsets.UTF_8);
        Files.createDirectories(tempDir.resolve("target"));
        Files.writeString(tempDir.resolve("target/App.class"), "bytecode", StandardCharsets.UTF_8);

        MockMvc mvc = MockMvcBuilders
                .standaloneSetup(new SourceExportController(new SourceExportService(tempDir.toString())))
                .build();

        MvcResult result = mvc.perform(get("/api/sys/export-source"))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Type", containsString("application/zip")))
                .andExpect(header().string("Content-Disposition", containsString("attachment")))
                .andExpect(header().string("Content-Disposition",
                        containsString("filename=\"framework-nocode.zip\"")))
                .andExpect(header().string("Cache-Control", containsString("no-store")))
                .andExpect(header().string("X-Content-Type-Options", "nosniff"))
                .andReturn();

        byte[] body = result.getResponse().getContentAsByteArray();
        assertThat(body).startsWith(0x50, 0x4b);
        assertThat(result.getResponse().getContentLength()).isEqualTo(body.length);
        assertThat(result.getResponse().getContentLength()).isGreaterThan(100);
    }
}
