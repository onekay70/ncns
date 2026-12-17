package io.nocode.framework.metadata;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;

/**
 * Stored field definition as returned by the metadata API.
 */
public record FieldSchema(
        String name,
        String label,
        String type,
        boolean required,
        boolean unique,
        JsonNode defaultValue,
        Integer maxLength,
        ArrayNode options,
        String relationModule,
        String relationDisplayField,
        String columnName) {}
