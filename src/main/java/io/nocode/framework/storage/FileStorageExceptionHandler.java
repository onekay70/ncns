package io.nocode.framework.storage;

import jakarta.servlet.http.HttpServletRequest;
import java.net.URI;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.multipart.support.MissingServletRequestPartException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.MultipartException;

/**
 * Maps upload failures to RFC 9457 problem responses.
 *
 * <p>No selectors: {@link MaxUploadSizeExceededException} can be raised while the servlet
 * container parses the multipart body, before a controller is selected.
 */
@RestControllerAdvice
@Order(Ordered.HIGHEST_PRECEDENCE)
public class FileStorageExceptionHandler {

    @ExceptionHandler(FileStorageException.class)
    public ResponseEntity<ProblemDetail> handleStorage(
            FileStorageException ex,
            HttpServletRequest request) {
        return build(ex.status(), ex.title(), ex.getMessage(), request);
    }

    @ExceptionHandler(MaxUploadSizeExceededException.class)
    public ResponseEntity<ProblemDetail> handleTooLarge(
            MaxUploadSizeExceededException ex,
            HttpServletRequest request) {
        return build(HttpStatus.PAYLOAD_TOO_LARGE, "File too large",
                "The maximum upload size is 10 MB.", request);
    }

    @ExceptionHandler(MissingServletRequestPartException.class)
    public ResponseEntity<ProblemDetail> handleMissingPart(
            MissingServletRequestPartException ex,
            HttpServletRequest request) {
        return build(HttpStatus.BAD_REQUEST, "Invalid upload",
                "Attach the file as multipart form field '" + ex.getRequestPartName() + "'.", request);
    }

    @ExceptionHandler(MultipartException.class)
    public ResponseEntity<ProblemDetail> handleMultipart(
            MultipartException ex,
            HttpServletRequest request) {
        return build(HttpStatus.BAD_REQUEST, "Invalid upload",
                "The multipart upload could not be read.", request);
    }

    private static ResponseEntity<ProblemDetail> build(
            HttpStatus status,
            String title,
            String detail,
            HttpServletRequest request) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, detail);
        problem.setTitle(title);
        problem.setInstance(URI.create(request.getRequestURI()));
        return ResponseEntity.status(status)
                .contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .body(problem);
    }
}
