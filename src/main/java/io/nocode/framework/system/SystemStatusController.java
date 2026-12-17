package io.nocode.framework.system;

import de.codecentric.boot.admin.server.config.AdminServerProperties;
import io.nocode.framework.config.DatabaseDescriptor;
import io.nocode.framework.config.DatabaseProperties;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.apache.catalina.util.ServerInfo;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.SpringBootVersion;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Read-only runtime snapshot used by the foundation console. It never exposes
 * credentials, JDBC query parameters or absolute filesystem paths.
 */
@RestController
@RequestMapping("/api/system")
public class SystemStatusController {

    private static final List<TableDefinition> METADATA_TABLES = List.of(
            new TableDefinition(
                    "_sys_modules",
                    "Modules",
                    "Registered modules, each bound to one physical table."),
            new TableDefinition(
                    "_sys_fields",
                    "Fields",
                    "Typed field definitions, constraints and UI settings."),
            new TableDefinition(
                    "_sys_relations",
                    "Relations",
                    "One-to-one, one-to-many and many-to-many links between modules."),
            new TableDefinition(
                    "_sys_workflows",
                    "Workflows",
                    "Trigger, condition, action and approval transition definitions for modules."),
            new TableDefinition(
                    "_sys_audit_logs",
                    "Audit logs",
                    "Immutable append-only trail of record changes and workflow transitions."));

    private final JdbcTemplate jdbcTemplate;

    private final DatabaseDescriptor database;

    private final DatabaseProperties databaseProperties;

    private final String bootstrapVersion;

    private final String jqueryVersion;

    public SystemStatusController(
            JdbcTemplate jdbcTemplate,
            DatabaseDescriptor database,
            DatabaseProperties databaseProperties,
            @Value("${app.frontend.bootstrap-version:5.3.9}") String bootstrapVersion,
            @Value("${app.frontend.jquery-version:4.1.0}") String jqueryVersion) {
        this.jdbcTemplate = jdbcTemplate;
        this.database = database;
        this.databaseProperties = databaseProperties;
        this.bootstrapVersion = bootstrapVersion;
        this.jqueryVersion = jqueryVersion;
    }

    @GetMapping("/status")
    public SystemStatus status() {
        Map<String, Object> databaseRow = jdbcTemplate.queryForMap("""
                SELECT current_database()                              AS database_name,
                       current_setting('server_version')               AS server_version,
                       current_setting('server_version_num')::integer  AS server_version_num,
                       inet_server_port()                              AS server_port
                """);

        String databaseName = String.valueOf(databaseRow.get("database_name"));
        String serverVersion = String.valueOf(databaseRow.get("server_version"));
        int serverVersionNum = ((Number) databaseRow.get("server_version_num")).intValue();
        int serverPort = ((Number) databaseRow.get("server_port")).intValue();
        boolean embedded = database.mode() == DatabaseDescriptor.Mode.EMBEDDED;
        String jdbcUrl = embedded
                ? "jdbc:postgresql://127.0.0.1:" + serverPort + "/" + databaseName
                : database.safeJdbcUrl();

        DatabaseInfo databaseInfo = new DatabaseInfo(
                database.mode().name(),
                jdbcUrl,
                databaseName,
                serverVersion,
                serverVersionNum / 10_000,
                embedded ? database.embeddedDataDirectory() : null,
                databaseProperties.getPool().getMaximumPoolSize());

        List<MetadataTable> tables = METADATA_TABLES.stream()
                .map(table -> new MetadataTable(
                        table.name(),
                        table.label(),
                        table.description(),
                        countRows(table.name())))
                .toList();
        long totalRecords = tables.stream().mapToLong(MetadataTable::records).sum();
        MetadataInfo metadata = new MetadataInfo(tables.size(), totalRecords, tables);

        RuntimeInfo runtime = new RuntimeInfo(
                System.getProperty("java.version"),
                springBootVersion(),
                tomcatVersion(),
                packageVersion(AdminServerProperties.class, "4.2.0"),
                bootstrapVersion,
                jqueryVersion);

        return new SystemStatus("no-code-framework", Instant.now(), runtime, databaseInfo, metadata);
    }

    private long countRows(String tableName) {
        // tableName comes exclusively from the fixed METADATA_TABLES constant list.
        Long count = jdbcTemplate.queryForObject("SELECT count(*) FROM " + tableName, Long.class);
        return count == null ? 0L : count;
    }

    private static String springBootVersion() {
        String version = SpringBootVersion.getVersion();
        return version == null || version.isBlank() ? "4.2.0" : version;
    }

    private static String tomcatVersion() {
        String serverInfo = ServerInfo.getServerInfo();
        if (serverInfo == null || serverInfo.isBlank()) {
            return "11.0.30";
        }
        String prefix = "Apache Tomcat/";
        return serverInfo.startsWith(prefix) ? serverInfo.substring(prefix.length()) : serverInfo;
    }

    private static String packageVersion(Class<?> type, String fallback) {
        Package typePackage = type.getPackage();
        String version = typePackage == null ? null : typePackage.getImplementationVersion();
        return version == null || version.isBlank() ? fallback : version;
    }

    private record TableDefinition(String name, String label, String description) {}

    public record SystemStatus(
            String application,
            Instant generatedAt,
            RuntimeInfo runtime,
            DatabaseInfo database,
            MetadataInfo metadata) {}

    public record RuntimeInfo(
            String java,
            String springBoot,
            String tomcat,
            String springBootAdmin,
            String bootstrap,
            String jquery) {}

    public record DatabaseInfo(
            String mode,
            String jdbcUrl,
            String databaseName,
            String serverVersion,
            int serverMajorVersion,
            String embeddedDataDirectory,
            int poolMaximumSize) {}

    public record MetadataInfo(int tableCount, long totalRecords, List<MetadataTable> tables) {}

    public record MetadataTable(String name, String label, String description, long records) {}
}
