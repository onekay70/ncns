package io.nocode.framework.metadata;

import java.util.Arrays;
import java.util.Locale;
import java.util.Optional;
import java.util.stream.Collectors;

/**
 * Supported no-code field types and their JSON blueprint names.
 */
public enum FieldType {

    STRING("string"),
    TEXT("text"),
    INTEGER("integer"),
    DECIMAL("decimal"),
    BOOLEAN("boolean"),
    DATE("date"),
    DATETIME("datetime"),
    JSONB("jsonb"),
    FILE("file"),
    IMAGE("image"),
    RELATION("relation");

    private final String jsonValue;

    FieldType(String jsonValue) {
        this.jsonValue = jsonValue;
    }

    public String jsonValue() {
        return jsonValue;
    }

    /** File and image fields store a validated reference to an uploaded file path. */
    public boolean isFileReference() {
        return this == FILE || this == IMAGE;
    }

    public static Optional<FieldType> fromJson(String value) {
        if (value == null) {
            return Optional.empty();
        }
        String normalized = value.trim().toLowerCase(Locale.ROOT);
        for (FieldType type : values()) {
            if (type.jsonValue.equals(normalized)) {
                return Optional.of(type);
            }
        }
        return Optional.empty();
    }

    public static String allowedJsonValues() {
        return Arrays.stream(values())
                .map(FieldType::jsonValue)
                .collect(Collectors.joining(", "));
    }
}
