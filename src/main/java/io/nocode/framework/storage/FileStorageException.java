package io.nocode.framework.storage;

import org.springframework.http.HttpStatus;

/** Upload/download failure mapped to an RFC 9457 problem response by the storage advice. */
public class FileStorageException extends RuntimeException {

    private final HttpStatus status;

    private final String title;

    public FileStorageException(HttpStatus status, String title, String detail) {
        super(detail);
        this.status = status;
        this.title = title;
    }

    public HttpStatus status() {
        return status;
    }

    public String title() {
        return title;
    }
}
