package io.nocode.framework.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.nocode.framework.config.DataSourceConfig.DatabaseTarget;
import java.time.Duration;
import org.junit.jupiter.api.Test;

class DataSourceConfigTest {

    @Test
    void allBlankSelectsEmbeddedDefaults() {
        DatabaseProperties properties = new DatabaseProperties();

        DatabaseDescriptor descriptor = DataSourceConfig.describe(properties);
        DatabaseTarget target = DataSourceConfig.resolveTarget(properties);

        assertThat(descriptor.mode()).isEqualTo(DatabaseDescriptor.Mode.EMBEDDED);
        assertThat(descriptor.safeJdbcUrl()).isNull();
        assertThat(descriptor.embeddedDataDirectory()).isEqualTo("./data/pgdata");
        assertThat(target.dataDirectory()).endsWith(java.nio.file.Path.of("data", "pgdata"));
        assertThat(target.embeddedPort()).isZero();
        assertThat(target.pool().maximumPoolSize()).isEqualTo(10);
    }

    @Test
    void allThreeValuesSelectExternalAndKeepSecretsOutOfDescriptor() {
        DatabaseProperties properties = external(
                "  jdbc:postgresql://db.example.com:5433/nocode?user=leak&password=top-secret&ssl=true  ",
                "  app_user  ",
                "  p@ss word  ");

        DatabaseDescriptor descriptor = DataSourceConfig.describe(properties);
        DatabaseTarget target = DataSourceConfig.resolveTarget(properties);

        assertThat(descriptor.mode()).isEqualTo(DatabaseDescriptor.Mode.EXTERNAL);
        assertThat(descriptor.safeJdbcUrl()).isEqualTo("jdbc:postgresql://db.example.com:5433/nocode");
        assertThat(descriptor.safeJdbcUrl()).doesNotContain("leak", "top-secret", "ssl");
        assertThat(descriptor.embeddedDataDirectory()).isNull();

        assertThat(target.username()).isEqualTo("app_user");
        assertThat(target.password()).isEqualTo("  p@ss word  ");
        assertThat(target.jdbcUrl()).contains("ssl=true");
        assertThat(target.toString()).doesNotContain("p@ss word", "top-secret", "leak");
    }

    @Test
    void urlAloneFailsFastWithMissingCredentials() {
        DatabaseProperties properties = external("jdbc:postgresql://db-host:5432/no_code", "", "");

        assertThatThrownBy(() -> DataSourceConfig.describe(properties))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("DB_USERNAME")
                .hasMessageContaining("DB_PASSWORD");
    }

    @Test
    void credentialsWithoutUrlFailFastInsteadOfFallingBackToEmbedded() {
        DatabaseProperties properties = external("", "nocode", "secret");

        assertThatThrownBy(() -> DataSourceConfig.describe(properties))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("DB_URL")
                .hasMessageNotContaining("secret");
    }

    @Test
    void urlWithOnlyUsernameFailsFast() {
        DatabaseProperties properties = external("jdbc:postgresql://db-host:5432/no_code", "nocode", " ");

        assertThatThrownBy(() -> DataSourceConfig.describe(properties))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("DB_PASSWORD");
    }

    @Test
    void nonPostgresqlUrlIsRejected() {
        DatabaseProperties properties = external("jdbc:mysql://db-host:3306/no_code", "nocode", "secret");

        assertThatThrownBy(() -> DataSourceConfig.describe(properties))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("PostgreSQL JDBC URL")
                .hasMessageNotContaining("secret");
    }

    @Test
    void connectionPoolConfigurationIsValidated() {
        DatabaseProperties properties = new DatabaseProperties();
        properties.getPool().setMaximumPoolSize(2);
        properties.getPool().setMinimumIdle(3);

        assertThatThrownBy(() -> DataSourceConfig.resolveTarget(properties))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("minimum-idle");
    }

    @Test
    void validationTimeoutMustBeShorterThanConnectionTimeout() {
        DatabaseProperties properties = new DatabaseProperties();
        properties.getPool().setConnectionTimeout(Duration.ofSeconds(2));
        properties.getPool().setValidationTimeout(Duration.ofSeconds(2));

        assertThatThrownBy(() -> DataSourceConfig.resolveTarget(properties))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("validation-timeout");
    }

    @Test
    void embeddedDataDirectoryMustNotBeBlank() {
        DatabaseProperties properties = new DatabaseProperties();
        properties.getEmbedded().setDataDir("   ");

        assertThatThrownBy(() -> DataSourceConfig.resolveTarget(properties))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("data-dir");
    }

    @Test
    void sanitizeHandlesUnparseableAndMultiHostUrlsWithoutLeakingSecrets() {
        String multiHost = "jdbc:postgresql://host-a:5432,host-b:5432/no_code?password=top-secret";

        assertThat(DataSourceConfig.sanitizeJdbcUrl(multiHost))
                .isEqualTo("jdbc:postgresql://<configured-host>/<database>")
                .doesNotContain("top-secret", "host-a", "host-b");
        assertThat(DataSourceConfig.sanitizeJdbcUrl("not a url with password=top-secret"))
                .doesNotContain("top-secret");
    }

    private static DatabaseProperties external(String url, String username, String password) {
        DatabaseProperties properties = new DatabaseProperties();
        properties.setUrl(url);
        properties.setUsername(username);
        properties.setPassword(password);
        return properties;
    }
}
