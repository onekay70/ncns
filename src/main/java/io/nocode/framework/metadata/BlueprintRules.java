package io.nocode.framework.metadata;

import java.util.List;

/**
 * Public dry-run validation for module blueprints that does not touch the database.
 *
 * <p>Uses the same rules as {@code POST /api/sys/modules}, so a blueprint that passes here
 * is structurally deployable (relation targets are still checked at deploy time).
 */
public final class BlueprintRules {

    private BlueprintRules() {
    }

    /** Returns the validation errors for a blueprint; an empty list means it is valid. */
    public static List<String> validationErrors(ModuleBlueprint blueprint) {
        try {
            ModuleBlueprintValidator.validate(blueprint);
            return List.of();
        } catch (BlueprintValidationException ex) {
            return ex.errors();
        }
    }

    /** Returns {@code true} when the blueprint passes every structural validation rule. */
    public static boolean isValid(ModuleBlueprint blueprint) {
        return validationErrors(blueprint).isEmpty();
    }
}
