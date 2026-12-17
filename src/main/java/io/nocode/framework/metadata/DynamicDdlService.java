package io.nocode.framework.metadata;

import io.nocode.framework.metadata.ModuleBlueprintValidator.ValidatedField;
import io.nocode.framework.metadata.ModuleBlueprintValidator.ValidatedModuleBlueprint;
import io.nocode.framework.metadata.ModuleBlueprintValidator.ValidatedWorkflow;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Generates and executes safe, idempotent PostgreSQL DDL for no-code modules.
 *
 * <p>Every physical table is prefixed with {@code app_} and carries the standard audit
 * columns {@code id}, {@code created_at}, {@code updated_at} and {@code deleted_at}.
 * All table and column identifiers are validated against
 * {@value ModuleBlueprintValidator#IDENTIFIER_REGEX} before being double-quoted; every
 * other DDL fragment (types, defaults, index definitions) is generated from a closed
 * whitelist rather than interpolated from raw request text.
 */
@Service
public class DynamicDdlService {

    private static final Logger log = LoggerFactory.getLogger(DynamicDdlService.class);

    static final Pattern IDENTIFIER_PATTERN = ModuleBlueprintValidator.IDENTIFIER_PATTERN;

    static final int MAX_IDENTIFIER_LENGTH = ModuleBlueprintValidator.MAX_IDENTIFIER_LENGTH;

    private final JdbcClient jdbcClient;

    private final ObjectMapper objectMapper;

    public DynamicDdlService(JdbcClient jdbcClient, ObjectMapper objectMapper) {
        this.jdbcClient = jdbcClient;
        this.objectMapper = objectMapper;
    }

    /**
     * Synchronizes the physical table with a validated blueprint.
     *
     * <p>Existing columns and data are never dropped, renamed or retyped here; those
     * changes are rejected by {@link MetadataService} before this method is called.
     *
     * @return the executed DDL statements for diagnostics and tests
     */
    public DdlSyncResult synchronizeTable(ValidatedModuleBlueprint blueprint) {
        if (blueprint == null) {
            throw new IllegalArgumentException("Validated module blueprint is required");
        }
        String tableName = requireTableIdentifier(blueprint.tableName());
        if (!tableName.equals(ModuleBlueprintValidator.TABLE_PREFIX + blueprint.moduleName())) {
            throw new IllegalArgumentException("Physical table must be " + ModuleBlueprintValidator.TABLE_PREFIX + "<moduleName>");
        }
        for (ValidatedField field : blueprint.fields()) {
            validateField(field);
        }

        List<String> statements = new ArrayList<>();
        boolean tableExisted = tableExists(tableName);
        if (!tableExisted) {
            execute(buildCreateTable(tableName, blueprint.fields()), statements);
        } else {
            ensureAuditColumns(tableName, statements);
        }

        // ADD COLUMN IF NOT EXISTS keeps every re-submission idempotent and self-heals missing columns.
        for (ValidatedField field : blueprint.fields()) {
            execute("ALTER TABLE " + quoteTable(tableName)
                    + " ADD COLUMN IF NOT EXISTS " + columnDefinition(tableName, field), statements);
        }

        // Workflow columns are system-managed and only injected while a workflow is enabled.
        if (blueprint.workflow() != null) {
            ensureWorkflowColumns(tableName, blueprint.workflow(), statements);
        }

        for (ValidatedField field : blueprint.fields()) {
            synchronizeIndexes(tableName, field, statements);
        }

        String triggerName = generatedName("trg_" + tableName + "_upd");
        execute("CREATE OR REPLACE TRIGGER " + quoteIdentifier(triggerName)
                + " BEFORE UPDATE ON " + quoteTable(tableName)
                + " FOR EACH ROW EXECUTE FUNCTION _sys_set_updated_at()", statements);

        return new DdlSyncResult(tableName, !tableExisted, statements);
    }

    /** Returns whether {@code app_*} exists as a table in the current schema. */
    public boolean tableExists(String tableName) {
        String safeTable = requireTableIdentifier(tableName);
        Boolean exists = jdbcClient.sql("""
                        SELECT EXISTS (
                            SELECT 1
                            FROM pg_class c
                            JOIN pg_namespace n ON n.oid = c.relnamespace
                            WHERE n.nspname = current_schema()
                              AND c.relname = :tableName
                              AND c.relkind IN ('r', 'p')
                        )
                        """)
                .param("tableName", safeTable)
                .query(Boolean.class)
                .single();
        return Boolean.TRUE.equals(exists);
    }

    /** Exact row count used before adding constraints to an existing table. */
    public long rowCount(String tableName) {
        String safeTable = requireTableIdentifier(tableName);
        if (!tableExists(safeTable)) {
            return 0L;
        }
        Long count = jdbcClient.sql("SELECT count(*) FROM " + quoteTable(safeTable))
                .query(Long.class)
                .single();
        return count == null ? 0L : count;
    }

    /** Column names currently present in the physical table. */
    public Set<String> existingColumns(String tableName) {
        String safeTable = requireTableIdentifier(tableName);
        if (!tableExists(safeTable)) {
            return Set.of();
        }
        List<String> columns = jdbcClient.sql("""
                        SELECT column_name
                        FROM information_schema.columns
                        WHERE table_schema = current_schema()
                          AND table_name = :tableName
                        """)
                .param("tableName", safeTable)
                .query(String.class)
                .list();
        return Set.copyOf(columns);
    }

    private void ensureAuditColumns(String tableName, List<String> statements) {
        String table = quoteTable(tableName);
        execute("ALTER TABLE " + table + " ADD COLUMN IF NOT EXISTS \"id\" BIGSERIAL PRIMARY KEY", statements);
        execute("ALTER TABLE " + table + " ADD COLUMN IF NOT EXISTS \"created_at\" TIMESTAMPTZ NOT NULL DEFAULT now()", statements);
        execute("ALTER TABLE " + table + " ADD COLUMN IF NOT EXISTS \"updated_at\" TIMESTAMPTZ NOT NULL DEFAULT now()", statements);
        execute("ALTER TABLE " + table + " ADD COLUMN IF NOT EXISTS \"deleted_at\" TIMESTAMPTZ", statements);
    }

    /**
     * Adds the workflow columns when the approval workflow is enabled. Existing rows receive
     * the initial status through the column default, and later changes to the initial status
     * update the default so raw inserts stay consistent.
     */
    private void ensureWorkflowColumns(String tableName, ValidatedWorkflow workflow, List<String> statements) {
        String table = quoteTable(tableName);
        String initial = singleQuoted(workflow.initialStatus());
        execute("ALTER TABLE " + table
                + " ADD COLUMN IF NOT EXISTS \"workflow_status\" VARCHAR(50) DEFAULT " + initial, statements);
        execute("ALTER TABLE " + table
                + " ALTER COLUMN \"workflow_status\" SET DEFAULT " + initial, statements);
        execute("ALTER TABLE " + table
                + " ADD COLUMN IF NOT EXISTS \"workflow_remarks\" TEXT", statements);
        String indexName = quoteIdentifier(generatedName("ix_" + tableName + "_wf_status"));
        execute("CREATE INDEX IF NOT EXISTS " + indexName
                + " ON " + table + " (\"workflow_status\")", statements);
    }

    private String buildCreateTable(String tableName, List<ValidatedField> fields) {
        StringBuilder ddl = new StringBuilder("CREATE TABLE IF NOT EXISTS ")
                .append(quoteTable(tableName))
                .append(" (\n    \"id\" BIGSERIAL PRIMARY KEY");
        for (ValidatedField field : fields) {
            ddl.append(",\n    ").append(columnDefinition(tableName, field));
        }
        ddl.append(",\n    \"created_at\" TIMESTAMPTZ NOT NULL DEFAULT now()")
                .append(",\n    \"updated_at\" TIMESTAMPTZ NOT NULL DEFAULT now()")
                .append(",\n    \"deleted_at\" TIMESTAMPTZ")
                .append("\n)");
        return ddl.toString();
    }

    private String columnDefinition(String tableName, ValidatedField field) {
        String column = quoteColumn(field.name());
        StringBuilder ddl = new StringBuilder(column).append(' ');

        if (field.type() == FieldType.RELATION) {
            String targetTable = requireTableIdentifier(ModuleBlueprintValidator.TABLE_PREFIX + field.relationModule());
            ddl.append("BIGINT");
            if (field.required()) {
                ddl.append(" NOT NULL REFERENCES ").append(quoteTable(targetTable))
                        .append(" (\"id\") ON DELETE RESTRICT");
            } else {
                ddl.append(" REFERENCES ").append(quoteTable(targetTable))
                        .append(" (\"id\") ON DELETE SET NULL");
            }
            return ddl.toString();
        }

        switch (field.type()) {
            case STRING -> {
                int length = field.maxLength() == null
                        ? ModuleBlueprintValidator.DEFAULT_STRING_LENGTH
                        : field.maxLength();
                ddl.append("VARCHAR(").append(length).append(')');
            }
            case TEXT -> {
                ddl.append("TEXT");
                if (field.maxLength() != null) {
                    String constraint = quoteIdentifier(
                            generatedName("ck_" + tableName + "_" + field.name() + "_len"));
                    ddl.append(" CONSTRAINT ").append(constraint)
                            .append(" CHECK (char_length(").append(column).append(") <= ")
                            .append(field.maxLength()).append(')');
                }
            }
            case INTEGER -> ddl.append("INTEGER");
            case DECIMAL -> ddl.append("NUMERIC");
            case BOOLEAN -> ddl.append("BOOLEAN");
            case DATE -> ddl.append("DATE");
            case DATETIME -> ddl.append("TIMESTAMPTZ");
            case JSONB -> ddl.append("JSONB");
            case FILE, IMAGE -> ddl.append("VARCHAR(500)");
            default -> throw new IllegalStateException("Unsupported field type: " + field.type());
        }

        if (field.defaultValue() != null) {
            ddl.append(" DEFAULT ").append(sqlLiteral(field));
        }
        if (field.required()) {
            ddl.append(" NOT NULL");
        }
        return ddl.toString();
    }

    private void synchronizeIndexes(String tableName, ValidatedField field, List<String> statements) {
        String quotedTable = quoteTable(tableName);
        String quotedColumn = quoteColumn(field.name());

        if (field.unique()) {
            String uniqueIndex = quoteIdentifier(generatedName("uq_" + tableName + "_" + field.name()));
            execute("CREATE UNIQUE INDEX IF NOT EXISTS " + uniqueIndex
                    + " ON " + quotedTable + " (" + quotedColumn + ")", statements);
        }

        if (field.type() == FieldType.JSONB) {
            String ginIndex = quoteIdentifier(generatedName("ix_" + tableName + "_" + field.name() + "_gin"));
            execute("CREATE INDEX IF NOT EXISTS " + ginIndex
                    + " ON " + quotedTable + " USING GIN (" + quotedColumn + ")", statements);
        } else if (field.type() == FieldType.RELATION) {
            String relationIndex = quoteIdentifier(generatedName("ix_" + tableName + "_" + field.name() + "_idx"));
            execute("CREATE INDEX IF NOT EXISTS " + relationIndex
                    + " ON " + quotedTable + " (" + quotedColumn + ")", statements);
        }
    }

    /**
     * Renders a validated default value as a SQL literal. No raw blueprint text is ever
     * used as SQL; single quotes are doubled and values are cast to their target types.
     */
    private String sqlLiteral(ValidatedField field) {
        JsonNode value = field.defaultValue();
        if (value == null) {
            throw new IllegalArgumentException("Field '" + field.name() + "' has no default value");
        }
        return switch (field.type()) {
            case STRING, TEXT -> singleQuoted(value.textValue());
            case INTEGER -> Integer.toString(value.intValue());
            case DECIMAL -> value.decimalValue().toPlainString();
            case BOOLEAN -> value.booleanValue() ? "TRUE" : "FALSE";
            case DATE -> singleQuoted(value.textValue()) + "::date";
            case DATETIME -> singleQuoted(value.textValue()) + "::timestamptz";
            case JSONB -> {
                String json = objectMapper.writeValueAsString(value);
                if (json.contains("\\u0000")) {
                    throw new IllegalArgumentException(
                            "JSONB default for field '" + field.name() + "' must not contain NUL characters");
                }
                yield singleQuoted(json) + "::jsonb";
            }
            case RELATION -> throw new IllegalArgumentException(
                    "Relation field '" + field.name() + "' cannot have a SQL default");
            case FILE, IMAGE -> throw new IllegalArgumentException(
                    "File field '" + field.name() + "' cannot have a SQL default");
        };
    }

    private static String singleQuoted(String value) {
        if (value.indexOf('\0') >= 0) {
            throw new IllegalArgumentException("SQL literals must not contain NUL characters");
        }
        return "'" + value.replace("'", "''") + "'";
    }

    private void execute(String sql, List<String> statements) {
        jdbcClient.sql(sql).update();
        statements.add(sql);
    }

    private void validateField(ValidatedField field) {
        requireColumnIdentifier(field.name());
        if (field.type() == null) {
            throw new IllegalArgumentException("Field type is required for '" + field.name() + "'");
        }
        if (field.type() == FieldType.RELATION) {
            requireTableIdentifier(ModuleBlueprintValidator.TABLE_PREFIX + field.relationModule());
        }
    }

    static String requireTableIdentifier(String tableName) {
        if (tableName == null
                || !tableName.startsWith(ModuleBlueprintValidator.TABLE_PREFIX)
                || tableName.length() < ModuleBlueprintValidator.TABLE_PREFIX.length() + 2
                || !IDENTIFIER_PATTERN.matcher(tableName).matches()) {
            throw new IllegalArgumentException("Unsafe table identifier");
        }
        return tableName;
    }

    static String requireColumnIdentifier(String columnName) {
        if (columnName == null
                || !IDENTIFIER_PATTERN.matcher(columnName).matches()
                || ModuleBlueprintValidator.isReservedColumnName(columnName)) {
            throw new IllegalArgumentException("Unsafe or reserved column identifier");
        }
        return columnName;
    }

    static String quoteTable(String tableName) {
        return "\"" + requireTableIdentifier(tableName) + "\"";
    }

    static String quoteColumn(String columnName) {
        return "\"" + requireColumnIdentifier(columnName) + "\"";
    }

    /** Quotes an internally generated object name (index, constraint, trigger). */
    static String quoteIdentifier(String identifier) {
        if (identifier == null || !IDENTIFIER_PATTERN.matcher(identifier).matches()) {
            throw new IllegalArgumentException("Unsafe generated SQL identifier");
        }
        return "\"" + identifier + "\"";
    }

    /**
     * Builds a deterministic PostgreSQL-safe object name within the 51-character
     * identifier limit, appending a short content hash when truncation is required.
     */
    static String generatedName(String rawName) {
        if (rawName == null || rawName.isEmpty()) {
            throw new IllegalArgumentException("Generated SQL name must not be empty");
        }
        String name = rawName;
        if (name.length() > MAX_IDENTIFIER_LENGTH) {
            String hash = sha256Hex(rawName).substring(0, 8);
            name = rawName.substring(0, MAX_IDENTIFIER_LENGTH - 9) + "_" + hash;
        }
        if (!IDENTIFIER_PATTERN.matcher(name).matches()) {
            throw new IllegalArgumentException("Generated SQL name is invalid");
        }
        return name;
    }

    private static String sha256Hex(String value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 is not available", ex);
        }
    }

    /** Result of a physical schema synchronization. */
    public record DdlSyncResult(String tableName, boolean tableCreated, List<String> statements) {

        public DdlSyncResult {
            statements = List.copyOf(statements);
        }
    }
}
