package io.nocode.framework.config;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import java.io.Closeable;
import java.io.IOException;
import java.io.PrintWriter;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.util.logging.Logger;
import javax.sql.DataSource;
import org.slf4j.LoggerFactory;

/**
 * A pooled {@link DataSource} that owns the embedded PostgreSQL process. Closing the
 * pool first and then stopping PostgreSQL keeps shutdown ordering deterministic.
 */
final class EmbeddedPostgresDataSource implements DataSource, Closeable {

    private static final org.slf4j.Logger log = LoggerFactory.getLogger(EmbeddedPostgresDataSource.class);

    private final EmbeddedPostgres postgres;

    private final HikariDataSource pool;

    EmbeddedPostgresDataSource(EmbeddedPostgres postgres, HikariConfig hikariConfig) {
        this.postgres = postgres;
        try {
            this.pool = new HikariDataSource(hikariConfig);
        } catch (RuntimeException | Error ex) {
            closePostgres(postgres, ex);
            throw ex;
        }
    }

    @Override
    public Connection getConnection() throws SQLException {
        return pool.getConnection();
    }

    @Override
    public Connection getConnection(String username, String password) throws SQLException {
        return pool.getConnection(username, password);
    }

    @Override
    public PrintWriter getLogWriter() throws SQLException {
        return pool.getLogWriter();
    }

    @Override
    public void setLogWriter(PrintWriter out) throws SQLException {
        pool.setLogWriter(out);
    }

    @Override
    public void setLoginTimeout(int seconds) throws SQLException {
        pool.setLoginTimeout(seconds);
    }

    @Override
    public int getLoginTimeout() throws SQLException {
        return pool.getLoginTimeout();
    }

    @Override
    public Logger getParentLogger() throws SQLFeatureNotSupportedException {
        return pool.getParentLogger();
    }

    @Override
    public <T> T unwrap(Class<T> iface) throws SQLException {
        if (iface.isInstance(this)) {
            return iface.cast(this);
        }
        return pool.unwrap(iface);
    }

    @Override
    public boolean isWrapperFor(Class<?> iface) throws SQLException {
        return iface.isInstance(this) || pool.isWrapperFor(iface);
    }

    @Override
    public void close() {
        try {
            pool.close();
        } finally {
            closePostgres(postgres, null);
        }
    }

    private static void closePostgres(EmbeddedPostgres postgres, Throwable primaryFailure) {
        try {
            postgres.close();
        } catch (IOException ex) {
            if (primaryFailure != null) {
                primaryFailure.addSuppressed(ex);
            } else {
                log.warn("Could not stop embedded PostgreSQL cleanly", ex);
            }
        }
    }
}
