package io.nocode.framework.metadata;

import jakarta.servlet.http.HttpServletRequest;
import java.net.URI;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/**
 * Maps metadata API failures to RFC 9457 problem responses without leaking SQL or stack traces.
 */
@RestControllerAdvice
public class MetadataExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(MetadataExceptionHandler.class);

    @ExceptionHandler(BlueprintValidationException.class)
    public ResponseEntity<ProblemDetail> handleBlueprintValidation(
            BlueprintValidationException ex,
            HttpServletRequest request) {
        ProblemDetail problem = problem(
                HttpStatus.BAD_REQUEST,
                "Invalid module blueprint",
                "The module blueprint contains validation errors.",
                request);
        problem.setProperty("errors", ex.errors());
        return ResponseEntity.badRequest().body(problem);
    }

    @ExceptionHandler(ModuleNotFoundException.class)
    public ResponseEntity<ProblemDetail> handleNotFound(
            ModuleNotFoundException ex,
            HttpServletRequest request) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND).body(problem(
                HttpStatus.NOT_FOUND, "Module not found", ex.getMessage(), request));
    }

    @ExceptionHandler(ModuleConflictException.class)
    public ResponseEntity<ProblemDetail> handleConflict(
            ModuleConflictException ex,
            HttpServletRequest request) {
        return ResponseEntity.status(HttpStatus.CONFLICT).body(problem(
                HttpStatus.CONFLICT, "Module schema conflict", ex.getMessage(), request));
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<ProblemDetail> handleUnreadableBody(
            HttpMessageNotReadableException ex,
            HttpServletRequest request) {
        return ResponseEntity.badRequest().body(problem(
                HttpStatus.BAD_REQUEST,
                "Malformed request body",
                "Request body must be valid JSON that matches the module blueprint format.",
                request));
    }

    @ExceptionHandler(DataIntegrityViolationException.class)
    public ResponseEntity<ProblemDetail> handleIntegrityViolation(
            DataIntegrityViolationException ex,
            HttpServletRequest request) {
        log.warn("Schema change rejected by PostgreSQL", ex);
        String cause = ex.getMostSpecificCause().getMessage();
        if (cause == null || cause.isBlank()) {
            cause = "a database constraint rejected the schema change";
        } else if (cause.length() > 500) {
            cause = cause.substring(0, 500) + "…";
        }
        return ResponseEntity.unprocessableEntity().body(problem(
                HttpStatus.UNPROCESSABLE_ENTITY,
                "Schema change rejected",
                "PostgreSQL rejected the schema change: " + cause,
                request));
    }

    @ExceptionHandler(DataAccessException.class)
    public ResponseEntity<ProblemDetail> handleDataAccess(
            DataAccessException ex,
            HttpServletRequest request) {
        log.error("Database operation failed", ex);
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body(problem(
                HttpStatus.INTERNAL_SERVER_ERROR,
                "Database operation failed",
                "The database operation could not be completed. Check the server log for details.",
                request));
    }

    private static ProblemDetail problem(
            HttpStatus status,
            String title,
            String detail,
            HttpServletRequest request) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, detail);
        problem.setTitle(title);
        problem.setInstance(URI.create(request.getRequestURI()));
        return problem;
    }
}
