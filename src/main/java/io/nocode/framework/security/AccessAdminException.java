package io.nocode.framework.security;

import java.util.List;
import org.springframework.http.HttpStatus;

/**
 * Failure raised by the user, role and permission administration API. Carries the HTTP status
 * so {@link AccessAdminExceptionHandler} can map it to an RFC 9457 problem response.
 */
public class AccessAdminException extends RuntimeException {

    private final HttpStatus status;

    private final List<String> errors;

    private AccessAdminException(HttpStatus status, String message, List<String> errors) {
        super(message);
        this.status = status;
        this.errors = errors == null ? List.of() : List.copyOf(errors);
    }

    public static AccessAdminException notFound(String message) {
        return new AccessAdminException(HttpStatus.NOT_FOUND, message, List.of());
    }

    public static AccessAdminException conflict(String message) {
        return new AccessAdminException(HttpStatus.CONFLICT, message, List.of());
    }

    public static AccessAdminException validation(String error) {
        return validation(List.of(error));
    }

    public static AccessAdminException validation(List<String> errors) {
        List<String> copy = errors == null || errors.isEmpty()
                ? List.of("The request contains validation errors.")
                : List.copyOf(errors);
        return new AccessAdminException(HttpStatus.BAD_REQUEST, String.join("; ", copy), copy);
    }

    public HttpStatus status() {
        return status;
    }

    public List<String> errors() {
        return errors;
    }
}
