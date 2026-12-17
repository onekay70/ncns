package io.nocode.framework.metadata;

import java.time.Instant;
import java.util.List;

/**
 * Portable JSON bundle holding every module blueprint (fields and approval workflow) of the
 * framework. It is the download format of {@code GET /api/sys/export-blueprints} and the
 * request body of {@code POST /api/sys/import-blueprints}.
 *
 * <p>The {@code format} and {@code version} markers let future revisions of the bundle be
 * detected before anything is imported. Each entry in {@code modules} has exactly the same
 * shape as the single-module blueprint accepted by {@code POST /api/sys/modules}:
 * {@code moduleName}, {@code label}, {@code softDelete}, {@code fields} and the optional
 * {@code workflow}. Physical table names, column names and timestamps are derived by the
 * server and therefore never exported.
 */
public record BlueprintBundle(
        String format,
        Integer version,
        Instant exportedAt,
        List<ModuleBlueprint> modules) {

    /** Marker stored in the {@code format} field of every exported bundle. */
    public static final String FORMAT = "nocode-blueprint-bundle";

    /** Bundle layout version understood by this server. */
    public static final int CURRENT_VERSION = 1;

    /** Builds a bundle stamped with the current format marker and version. */
    public static BlueprintBundle of(Instant exportedAt, List<ModuleBlueprint> modules) {
        return new BlueprintBundle(FORMAT, CURRENT_VERSION, exportedAt, List.copyOf(modules));
    }

    /**
     * Result summary of an import, returned with HTTP 200.
     *
     * @param imported number of modules synchronised in this import
     * @param created number of modules whose table and metadata were newly created
     * @param updated number of existing modules whose schema was updated additively
     * @param modules per-module outcome in the order the modules were applied
     */
    public record ImportResult(
            int imported,
            int created,
            int updated,
            List<ImportedModule> modules) {

        public ImportResult {
            modules = modules == null ? List.of() : List.copyOf(modules);
        }

        /** Outcome for one imported module. */
        public record ImportedModule(
                String moduleName,
                String action,
                String tableName,
                int fieldCount) {}
    }
}
