package io.nocode.framework.export;

/**
 * Raised when the project source directory cannot be scanned or archived.
 */
public class SourceExportException extends RuntimeException {

    public SourceExportException(String message) {
        super(message);
    }

    public SourceExportException(String message, Throwable cause) {
        super(message, cause);
    }
}
