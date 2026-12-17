package io.nocode.framework.config;

import java.util.Objects;

/**
 * Safe, secret-free description of the active database target. Suitable for status
 * endpoints, logs and diagnostics.
 *
 * @param mode {@code EMBEDDED} or {@code EXTERNAL}
 * @param safeJdbcUrl sanitized external JDBC URL; {@code null} in embedded mode
 * @param embeddedDataDirectory configured embedded data directory; {@code null} in external mode
 */
public record DatabaseDescriptor(Mode mode, String safeJdbcUrl, String embeddedDataDirectory) {

    public enum Mode {
        EMBEDDED,
        EXTERNAL
    }

    public DatabaseDescriptor {
        Objects.requireNonNull(mode, "mode");
        if (mode == Mode.EXTERNAL && (safeJdbcUrl == null || safeJdbcUrl.isBlank())) {
            throw new IllegalArgumentException("safeJdbcUrl is required in external mode");
        }
        if (mode == Mode.EMBEDDED && (embeddedDataDirectory == null || embeddedDataDirectory.isBlank())) {
            throw new IllegalArgumentException("embeddedDataDirectory is required in embedded mode");
        }
    }
}
