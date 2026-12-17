package io.nocode.framework;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Boots the application twice against the same embedded data directory to prove
 * that metadata persists across restarts instead of being recreated in a temp folder.
 */
class EmbeddedPersistenceIntegrationTest {

    @Test
    void embeddedMetadataSurvivesApplicationRestart() {
        Path dataDirectory = Path.of("target/test-data/persistence-" + UUID.randomUUID()).toAbsolutePath();
        String marker = "Persisted " + UUID.randomUUID();

        try (ConfigurableApplicationContext first = start(dataDirectory)) {
            first.getBean(JdbcTemplate.class).update("""
                    insert into _sys_modules (module_key, display_name, table_name)
                    values ('persistence_probe', ?, 'persistence_probe')
                    """, marker);
        }

        try (ConfigurableApplicationContext second = start(dataDirectory)) {
            String reloaded = second.getBean(JdbcTemplate.class).queryForObject("""
                    select display_name from _sys_modules where module_key = 'persistence_probe'
                    """, String.class);

            assertThat(reloaded).isEqualTo(marker);
            assertThat(second.getBean(JdbcTemplate.class).queryForObject(
                    "select count(*) from _sys_modules where module_key = 'persistence_probe'", Integer.class))
                    .isEqualTo(1);
        }
    }

    private static ConfigurableApplicationContext start(Path dataDirectory) {
        return new SpringApplicationBuilder(NoCodeFrameworkApplication.class)
                .run("--server.port=0",
                        "--spring.boot.admin.client.enabled=false",
                        "--spring.thymeleaf.check-template-location=false",
                        "--app.database.embedded.data-dir=" + dataDirectory,
                        "--app.database.embedded.port=0",
                        "--logging.level.root=WARN");
    }
}
