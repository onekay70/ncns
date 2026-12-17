package io.nocode.framework.metadata;

import java.util.List;

/**
 * Raised when a module blueprint is syntactically or semantically invalid.
 */
public class BlueprintValidationException extends RuntimeException {

    private final List<String> errors;

    public BlueprintValidationException(List<String> errors) {
        super("Module blueprint is invalid: " + String.join("; ", errors));
        this.errors = List.copyOf(errors);
    }

    public List<String> errors() {
        return errors;
    }
}
