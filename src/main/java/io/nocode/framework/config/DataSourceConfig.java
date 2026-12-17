package io.nocode.framework.config;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import javax.sql.DataSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Selects the database target for the framework.
 *
 * <ul>
 *   <li>No external values: start embedded PostgreSQL 18 and persist to
 *       {@code ./data/pgdata}.</li>
 *   <li>All three external values: connect to the supplied PostgreSQL 18 server.</li>
 *   <li>Only some external values: fail fast with an actionable configuration error.</li>
 * </ul>
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(DatabaseProperties.class)
public class DataSourceConfig {

    private static final Logger log = LoggerFactory.getLogger(DataSourceConfig.class);

    private static final String JDBC_PREFIX = "jdbc:postgresql:";

    private static final String EMBEDDED_USER = "postgres";

    /** Password is ignored because the bundled cluster is initialized with local trust auth. */
    private static final String EMBEDDED_PASSWORD = "postgres";

    private static final int MIN_POOL_TIMEOUT_MILLIS = 250;

    @Bean
    public DatabaseDescriptor databaseDescriptor(DatabaseProperties properties) {
        return describe(properties);
    }

    /**
     * Builds a safe description of the database target and validates the configuration
     * before any connection attempt is made.
     */
    static DatabaseDescriptor describe(DatabaseProperties properties) {
        DatabaseTarget target = resolveTarget(properties);
        return switch (target.mode()) {
            case EMBEDDED -> new DatabaseDescriptor(
                    DatabaseDescriptor.Mode.EMBEDDED,
                    null,
                    properties.getEmbedded().getDataDir().trim());
            case EXTERNAL -> new DatabaseDescriptor(
                    DatabaseDescriptor.Mode.EXTERNAL,
                    sanitizeJdbcUrl(target.jdbcUrl()),
                    null);
        };
    }

    @Bean(destroyMethod = "close")
    public DataSource dataSource(DatabaseProperties properties) {
        DatabaseTarget target = resolveTarget(properties);
        return switch (target.mode()) {
            case EXTERNAL -> openExternal(target);
            case EMBEDDED -> openEmbedded(target);
        };
    }

    private static HikariDataSource openExternal(DatabaseTarget target) {
        log.info("Database mode: EXTERNAL PostgreSQL 18 at {}", sanitizeJdbcUrl(target.jdbcUrl()));
        HikariConfig hikari = hikariConfig(
                "nocode-external",
                target.jdbcUrl(),
                target.username(),
                target.password(),
                target.pool());
        return new HikariDataSource(hikari);
    }

    private static DataSource openEmbedded(DatabaseTarget target) {
        log.info("Database mode: EMBEDDED PostgreSQL 18 (data directory: {})", target.dataDirectory());
        EmbeddedPostgres postgres = startEmbedded(target);
        String jdbcUrl = "jdbc:postgresql://127.0.0.1:" + postgres.getPort() + "/postgres";
        try {
            HikariConfig hikari = hikariConfig(
                    "nocode-embedded",
                    jdbcUrl,
                    EMBEDDED_USER,
                    EMBEDDED_PASSWORD,
                    target.pool());
            return new EmbeddedPostgresDataSource(postgres, hikari);
        } catch (RuntimeException | Error ex) {
            closeAfterFailedPoolStart(postgres, ex);
            throw ex;
        }
    }

    private static EmbeddedPostgres startEmbedded(DatabaseTarget target) {
        Path dataDirectory = target.dataDirectory();
        try {
            Files.createDirectories(dataDirectory);
        } catch (IOException ex) {
            throw new IllegalStateException(
                    "Cannot create embedded PostgreSQL data directory " + dataDirectory, ex);
        }

        int maxConnections = Math.max(target.embeddedMaxConnections(), target.pool().maximumPoolSize() + 10);
        EmbeddedPostgres.Builder builder = EmbeddedPostgres.builder()
                .setDataDirectory(dataDirectory)
                .setCleanDataDirectory(false)
                .setRegisterShutdownHook(false)
                .setPort(target.embeddedPort())
                .setPGStartupWait(target.startupTimeout())
                .setServerConfig("listen_addresses", "127.0.0.1")
                // Zonky passes -F for test speed; persistent application data must keep fsync on.
                .setServerConfig("fsync", "on")
                .setServerConfig("max_connections", Integer.toString(maxConnections));
        try {
            return builder.start();
        } catch (IOException ex) {
            throw new IllegalStateException(
                    "Embedded PostgreSQL 18 could not start using data directory " + dataDirectory
                            + ". Remove the directory only if it does not contain data you need, or configure an external database.",
                    ex);
        }
    }

    private static HikariConfig hikariConfig(
            String poolName,
            String jdbcUrl,
            String username,
            String password,
            PoolSettings pool) {
        HikariConfig config = new HikariConfig();
        config.setPoolName(poolName);
        config.setDriverClassName("org.postgresql.Driver");
        config.setJdbcUrl(jdbcUrl);
        config.setUsername(username);
        config.setPassword(password);
        config.setMaximumPoolSize(pool.maximumPoolSize());
        config.setMinimumIdle(pool.minimumIdle());
        config.setConnectionTimeout(pool.connectionTimeout().toMillis());
        config.setValidationTimeout(pool.validationTimeout().toMillis());
        config.setInitializationFailTimeout(pool.connectionTimeout().toMillis());
        config.setAutoCommit(true);
        return config;
    }

    private static void closeAfterFailedPoolStart(EmbeddedPostgres postgres, Throwable primaryFailure) {
        try {
            postgres.close();
        } catch (IOException closeFailure) {
            primaryFailure.addSuppressed(closeFailure);
        }
    }

    static DatabaseTarget resolveTarget(DatabaseProperties properties) {
        boolean urlSet = hasText(properties.getUrl());
        boolean usernameSet = hasText(properties.getUsername());
        boolean passwordSet = hasText(properties.getPassword());

        if (!urlSet && !usernameSet && !passwordSet) {
            return embeddedTarget(properties);
        }
        if (!urlSet) {
            throw new IllegalStateException(
                    "Incomplete external database configuration: DB_URL is missing. "
                            + "Set DB_URL, DB_USERNAME and DB_PASSWORD, or leave all three blank to use embedded PostgreSQL 18.");
        }
        if (!usernameSet || !passwordSet) {
            throw new IllegalStateException(
                    "Incomplete external database configuration: DB_USERNAME and DB_PASSWORD are required when DB_URL is set.");
        }

        String jdbcUrl = properties.getUrl().trim();
        if (!jdbcUrl.startsWith(JDBC_PREFIX) || jdbcUrl.length() == JDBC_PREFIX.length()) {
            throw new IllegalStateException(
                    "DB_URL must be a PostgreSQL JDBC URL such as jdbc:postgresql://db-host:5432/no_code");
        }

        PoolSettings pool = validatedPool(properties);
        return new DatabaseTarget(
                DatabaseDescriptor.Mode.EXTERNAL,
                jdbcUrl,
                properties.getUsername().trim(),
                properties.getPassword(),
                null,
                0,
                Duration.ZERO,
                0,
                pool);
    }

    private static DatabaseTarget embeddedTarget(DatabaseProperties properties) {
        DatabaseProperties.Embedded embedded = properties.getEmbedded();
        String configuredDirectory = embedded.getDataDir();
        if (!hasText(configuredDirectory)) {
            throw new IllegalStateException("app.database.embedded.data-dir must not be blank");
        }
        if (embedded.getPort() < 0 || embedded.getPort() > 65535) {
            throw new IllegalStateException("app.database.embedded.port must be between 0 and 65535");
        }
        if (embedded.getStartupTimeout() == null || embedded.getStartupTimeout().isNegative()
                || embedded.getStartupTimeout().isZero()) {
            throw new IllegalStateException("app.database.embedded.startup-timeout must be positive");
        }
        if (embedded.getMaxConnections() < 2) {
            throw new IllegalStateException("app.database.embedded.max-connections must be at least 2");
        }

        PoolSettings pool = validatedPool(properties);
        Path dataDirectory = Path.of(configuredDirectory.trim()).toAbsolutePath().normalize();
        return new DatabaseTarget(
                DatabaseDescriptor.Mode.EMBEDDED,
                null,
                EMBEDDED_USER,
                EMBEDDED_PASSWORD,
                dataDirectory,
                embedded.getPort(),
                embedded.getStartupTimeout(),
                embedded.getMaxConnections(),
                pool);
    }

    private static PoolSettings validatedPool(DatabaseProperties properties) {
        DatabaseProperties.Pool pool = properties.getPool();
        if (pool.getMaximumPoolSize() < 1) {
            throw new IllegalStateException("app.database.pool.maximum-pool-size must be at least 1");
        }
        if (pool.getMinimumIdle() < 0 || pool.getMinimumIdle() > pool.getMaximumPoolSize()) {
            throw new IllegalStateException(
                    "app.database.pool.minimum-idle must be between 0 and app.database.pool.maximum-pool-size");
        }
        Duration connectionTimeout = pool.getConnectionTimeout();
        Duration validationTimeout = pool.getValidationTimeout();
        if (connectionTimeout == null || connectionTimeout.toMillis() < MIN_POOL_TIMEOUT_MILLIS) {
            throw new IllegalStateException("app.database.pool.connection-timeout must be at least 250ms");
        }
        if (validationTimeout == null || validationTimeout.toMillis() < MIN_POOL_TIMEOUT_MILLIS) {
            throw new IllegalStateException("app.database.pool.validation-timeout must be at least 250ms");
        }
        if (validationTimeout.compareTo(connectionTimeout) >= 0) {
            throw new IllegalStateException(
                    "app.database.pool.validation-timeout must be shorter than app.database.pool.connection-timeout");
        }
        return new PoolSettings(
                pool.getMaximumPoolSize(),
                pool.getMinimumIdle(),
                connectionTimeout,
                validationTimeout);
    }

    /**
     * Removes credentials, query parameters and fragments from a JDBC URL for display.
     */
    static String sanitizeJdbcUrl(String jdbcUrl) {
        String fallback = "jdbc:postgresql://<configured-host>/<database>";
        try {
            String raw = jdbcUrl.startsWith("jdbc:") ? jdbcUrl.substring("jdbc:".length()) : jdbcUrl;
            URI uri = URI.create(raw);
            if (uri.getScheme() == null || uri.getHost() == null) {
                return fallback;
            }
            StringBuilder safe = new StringBuilder("jdbc:").append(uri.getScheme()).append("://").append(uri.getHost());
            if (uri.getPort() != -1) {
                safe.append(':').append(uri.getPort());
            }
            if (uri.getPath() != null && !uri.getPath().isEmpty()) {
                safe.append(uri.getPath());
            }
            return safe.toString();
        } catch (IllegalArgumentException ex) {
            return fallback;
        }
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }

    record PoolSettings(
            int maximumPoolSize,
            int minimumIdle,
            Duration connectionTimeout,
            Duration validationTimeout) {}

    record DatabaseTarget(
            DatabaseDescriptor.Mode mode,
            String jdbcUrl,
            String username,
            String password,
            Path dataDirectory,
            int embeddedPort,
            Duration startupTimeout,
            int embeddedMaxConnections,
            PoolSettings pool) {

        @Override
        public String toString() {
            return "DatabaseTarget[mode=" + mode + ", jdbcUrl=" + sanitizeJdbcUrl(String.valueOf(jdbcUrl))
                    + ", username=" + username + ", password=***]";
        }
    }
}
