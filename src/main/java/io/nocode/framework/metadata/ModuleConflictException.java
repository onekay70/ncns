package io.nocode.framework.metadata;

/**
 * Raised when a blueprint would break an existing module, its physical table,
 * or the additive schema-evolution rules.
 */
public class ModuleConflictException extends RuntimeException {

    public ModuleConflictException(String message) {
        super(message);
    }
}
