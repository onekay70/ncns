package io.nocode.framework.security;

import jakarta.servlet.http.HttpServletRequest;
import java.net.URI;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

/**
 * Maps administration API failures to RFC 9457 problem responses without leaking SQL.
 * Scoped to the user, role and permission controllers.
 */
@RestControllerAdvice(assignableTypes = {
        UserAdminController.class,
        RoleAdminController.class,
        PermissionAdminController.class})
@Order(Ordered.HIGHEST_PRECEDENCE)
public class AccessAdminExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(AccessAdminExceptionHandler.class);

    @ExceptionHandler(AccessAdminException.class)
    public ResponseEntity<ProblemDetail> handleAdminException(
            AccessAdminException ex,
            HttpServletRequest request) {
        HttpStatus status = ex.status();
        String title = switch (status.value()) {
            case 400 -> "Invalid request";
            case 404 -> "Not found";
            default -> "Conflict";
        };
        ProblemDetail problem = problem(status, title, ex.getMessage(), request);
        if (!ex.errors().isEmpty()) {
            problem.setProperty("errors", ex.errors());
        }
        return ResponseEntity.status(status).body(problem);
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<ProblemDetail> handleUnreadableBody(
            HttpMessageNotReadableException ex,
            HttpServletRequest request) {
        return ResponseEntity.badRequest().body(problem(
                HttpStatus.BAD_REQUEST,
                "Malformed request body",
                "Request body must be valid JSON matching the expected object shape.",
                request));
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<ProblemDetail> handleTypeMismatch(
            MethodArgumentTypeMismatchException ex,
            HttpServletRequest request) {
        String parameter = ex.getName() == null ? "path" : ex.getName();
        return ResponseEntity.badRequest().body(problem(
                HttpStatus.BAD_REQUEST,
                "Invalid request parameter",
                "Parameter '" + parameter + "' has an invalid value.",
                request));
    }

    @ExceptionHandler(DataIntegrityViolationException.class)
    public ResponseEntity<ProblemDetail> handleIntegrityViolation(
            DataIntegrityViolationException ex,
            HttpServletRequest request) {
        log.warn("Administration write rejected by PostgreSQL constraint", ex);
        return ResponseEntity.status(HttpStatus.CONFLICT).body(problem(
                HttpStatus.CONFLICT,
                "Conflict",
                "The change could not be saved because a database constraint would be violated.",
                request));
    }

    @ExceptionHandler(DataAccessException.class)
    public ResponseEntity<ProblemDetail> handleDataAccess(
            DataAccessException ex,
            HttpServletRequest request) {
        log.error("Administration database operation failed", ex);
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
