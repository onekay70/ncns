package io.nocode.framework.config;

import java.nio.charset.StandardCharsets;
import java.util.UUID;
import javax.sql.DataSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;

/**
 * Verifies PostgreSQL 18 compatibility, applies {@code db/schema-sys.sql}, and seeds the
 * default administrator account when {@code _sys_users} is empty.
 *
 * <p>The script is idempotent, so every startup safely ensures that the metadata and
 * auth/RBAC tables and their indexes/triggers exist. It runs before the web server starts.
 */
@Component
public class SysSchemaInitializer implements InitializingBean {

    public static final String SCHEMA_LOCATION = "db/schema-sys.sql";

    public static final String DEFAULT_ADMIN_USERNAME = "admin";

    public static final String DEFAULT_ADMIN_PASSWORD = "admin123";

    public static final String SUPER_ADMIN_ROLE = "SUPER_ADMIN";

    static final int REQUIRED_POSTGRESQL_MAJOR = 18;

    private static final Logger log = LoggerFactory.getLogger(SysSchemaInitializer.class);

    private final DataSource dataSource;

    private final JdbcTemplate jdbcTemplate;

    private final PasswordEncoder passwordEncoder;

    public SysSchemaInitializer(
            DataSource dataSource, JdbcTemplate jdbcTemplate, PasswordEncoder passwordEncoder) {
        this.dataSource = dataSource;
        this.jdbcTemplate = jdbcTemplate;
        this.passwordEncoder = passwordEncoder;
    }

    @Override
    public void afterPropertiesSet() {
        String serverVersion = jdbcTemplate.queryForObject(
                "select current_setting('server_version')", String.class);
        Integer serverVersionNum = jdbcTemplate.queryForObject(
                "select current_setting('server_version_num')::integer", Integer.class);
        int majorVersion = serverVersionNum == null ? -1 : serverVersionNum / 10_000;
        if (majorVersion != REQUIRED_POSTGRESQL_MAJOR) {
            throw new IllegalStateException("PostgreSQL " + REQUIRED_POSTGRESQL_MAJOR
                    + " is required, but the connected server reports " + serverVersion
                    + ". Point DB_URL at a PostgreSQL 18 database or leave it blank to use embedded PostgreSQL 18.");
        }

        ResourceDatabasePopulator populator = new ResourceDatabasePopulator();
        populator.setSqlScriptEncoding(StandardCharsets.UTF_8.name());
        populator.setContinueOnError(false);
        populator.addScript(new ClassPathResource(SCHEMA_LOCATION));
        populator.execute(dataSource);

        seedDefaultAdminIfNeeded();

        log.info("Core metadata schema '{}' is ready on PostgreSQL {}", SCHEMA_LOCATION, serverVersion);
    }

    /**
     * Seeds the built-in SUPER_ADMIN role and default admin user only while there are no
     * accounts. Existing users, roles and changed passwords are never overwritten.
     */
    private void seedDefaultAdminIfNeeded() {
        Boolean hasUsers = jdbcTemplate.queryForObject(
                "SELECT EXISTS (SELECT 1 FROM _sys_users)", Boolean.class);
        if (Boolean.TRUE.equals(hasUsers)) {
            return;
        }

        jdbcTemplate.update("""
                INSERT INTO _sys_roles (role_code, role_name)
                VALUES (?, 'Super Administrator')
                ON CONFLICT (role_code) DO NOTHING
                """, SUPER_ADMIN_ROLE);

        String passwordHash = passwordEncoder.encode(DEFAULT_ADMIN_PASSWORD);
        UUID adminId = jdbcTemplate.queryForObject("""
                INSERT INTO _sys_users (username, password_hash, full_name, email, active)
                VALUES (?, ?, 'System Administrator', 'admin@localhost', true)
                ON CONFLICT (username) DO UPDATE SET username = EXCLUDED.username
                RETURNING id
                """, UUID.class, DEFAULT_ADMIN_USERNAME, passwordHash);

        jdbcTemplate.update("""
                INSERT INTO _sys_user_roles (user_id, role_id)
                SELECT ?, r.id FROM _sys_roles r WHERE r.role_code = ?
                ON CONFLICT DO NOTHING
                """, adminId, SUPER_ADMIN_ROLE);

        log.info("Seeded default '{}' role and first-run user '{}'",
                SUPER_ADMIN_ROLE, DEFAULT_ADMIN_USERNAME);
    }
}
