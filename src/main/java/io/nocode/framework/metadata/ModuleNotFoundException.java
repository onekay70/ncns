package io.nocode.framework.metadata;

/**
 * Raised when metadata for a requested module does not exist.
 */
public class ModuleNotFoundException extends RuntimeException {

    public ModuleNotFoundException(String moduleName) {
        super("Module '" + moduleName + "' was not found.");
    }
}
