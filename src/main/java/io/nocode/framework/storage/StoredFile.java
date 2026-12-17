package io.nocode.framework.storage;

/**
 * Response returned by {@code POST /api/files/upload}.
 *
 * @param filename stored name (UUID prefix plus sanitized original name)
 * @param originalFilename original client file name after path/control-character cleanup
 * @param url reference to store in a {@code file}/{@code image} field
 * @param contentType detected media type
 * @param size file size in bytes
 */
public record StoredFile(
        String filename,
        String originalFilename,
        String url,
        String contentType,
        long size) {}
