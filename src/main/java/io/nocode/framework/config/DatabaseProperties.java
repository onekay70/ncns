package io.nocode.framework.config;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Configuration for the hybrid database subsystem.
 *
 * <p>All three external values ({@code url}, {@code username}, {@code password}) are
 * intentionally blank by default. Leaving all three blank selects embedded PostgreSQL 18.
 */
@ConfigurationProperties(prefix = "app.database")
public class DatabaseProperties {

    /** External JDBC URL, normally supplied through the {@code DB_URL} environment variable. */
    private String url = "";

    /** External database user, normally supplied through {@code DB_USERNAME}. */
    private String username = "";

    /** External database password, normally supplied through {@code DB_PASSWORD}. */
    private String password = "";

    private final Embedded embedded = new Embedded();

    private final Pool pool = new Pool();

    public String getUrl() {
        return url;
    }

    public void setUrl(String url) {
        this.url = url;
    }

    public String getUsername() {
        return username;
    }

    public void setUsername(String username) {
        this.username = username;
    }

    public String getPassword() {
        return password;
    }

    public void setPassword(String password) {
        this.password = password;
    }

    public Embedded getEmbedded() {
        return embedded;
    }

    public Pool getPool() {
        return pool;
    }

    public static class Embedded {

        /** Directory holding the PostgreSQL cluster; persisted across restarts. */
        private String dataDir = "./data/pgdata";

        /** 0 lets the OS pick a free loopback port. */
        private int port = 0;

        /** How long startup waits for the embedded server to accept connections. */
        private Duration startupTimeout = Duration.ofSeconds(60);

        /** Upper bound used for PostgreSQL's max_connections. */
        private int maxConnections = 100;

        public String getDataDir() {
            return dataDir;
        }

        public void setDataDir(String dataDir) {
            this.dataDir = dataDir;
        }

        public int getPort() {
            return port;
        }

        public void setPort(int port) {
            this.port = port;
        }

        public Duration getStartupTimeout() {
            return startupTimeout;
        }

        public void setStartupTimeout(Duration startupTimeout) {
            this.startupTimeout = startupTimeout;
        }

        public int getMaxConnections() {
            return maxConnections;
        }

        public void setMaxConnections(int maxConnections) {
            this.maxConnections = maxConnections;
        }
    }

    public static class Pool {

        private int maximumPoolSize = 10;

        private int minimumIdle = 2;

        private Duration connectionTimeout = Duration.ofSeconds(10);

        private Duration validationTimeout = Duration.ofSeconds(5);

        public int getMaximumPoolSize() {
            return maximumPoolSize;
        }

        public void setMaximumPoolSize(int maximumPoolSize) {
            this.maximumPoolSize = maximumPoolSize;
        }

        public int getMinimumIdle() {
            return minimumIdle;
        }

        public void setMinimumIdle(int minimumIdle) {
            this.minimumIdle = minimumIdle;
        }

        public Duration getConnectionTimeout() {
            return connectionTimeout;
        }

        public void setConnectionTimeout(Duration connectionTimeout) {
            this.connectionTimeout = connectionTimeout;
        }

        public Duration getValidationTimeout() {
            return validationTimeout;
        }

        public void setValidationTimeout(Duration validationTimeout) {
            this.validationTimeout = validationTimeout;
        }
    }
}
