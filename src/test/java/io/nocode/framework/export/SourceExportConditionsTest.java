package io.nocode.framework.export;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;

/**
 * The endpoint is temporary: it must only exist while {@code app.source-export.enabled=true}.
 */
class SourceExportConditionsTest {

    @TempDir
    Path tempDir;

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(ExportBeans.class);

    @Test
    void beansAreAbsentWhenThePropertyIsMissingOrFalse() {
        runner.run(context -> {
            assertThat(context).doesNotHaveBean(SourceExportController.class);
            assertThat(context).doesNotHaveBean(SourceExportService.class);
        });
        runner.withPropertyValues("app.source-export.enabled=false")
                .run(context -> {
                    assertThat(context).doesNotHaveBean(SourceExportController.class);
                    assertThat(context).doesNotHaveBean(SourceExportService.class);
                });
    }

    @Test
    void beansAreRegisteredWhenEnabledAndFailFastOnAnInvalidRoot() throws Exception {
        Files.writeString(tempDir.resolve("pom.xml"), "<project/>");

        runner.withPropertyValues(
                        "app.source-export.enabled=true",
                        "app.source-export.root=" + tempDir)
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasSingleBean(SourceExportController.class);
                    assertThat(context).hasSingleBean(SourceExportService.class);
                    assertThat(context.getBean(SourceExportService.class).root()).isEqualTo(tempDir.toAbsolutePath().normalize());
                });

        Path notAProject = Files.createDirectory(tempDir.resolve("empty"));
        runner.withPropertyValues(
                        "app.source-export.enabled=true",
                        "app.source-export.root=" + notAProject)
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure())
                            .hasRootCauseMessage("Source export root does not look like the project directory (pom.xml missing): "
                                    + notAProject.toAbsolutePath().normalize());
                });
    }

    @Configuration(proxyBeanMethods = false)
    @Import({SourceExportService.class, SourceExportController.class})
    static class ExportBeans {}
}
