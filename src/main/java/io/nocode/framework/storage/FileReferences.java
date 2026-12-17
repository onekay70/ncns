package io.nocode.framework.storage;

import java.util.regex.Pattern;

/**
 * Grammar of file references stored in {@code file}/{@code image} fields.
 *
 * <p>A reference is {@code /api/files/<uuid>-<safe-original-name>} and is produced only by
 * {@link FileStorageService}; data API validation rejects anything else.
 */
public final class FileReferences {

    /** URL prefix under which uploaded files are served. */
    public static final String URL_PREFIX = "/api/files/";

    private static final Pattern FILENAME = Pattern.compile(
            "^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}-[A-Za-z0-9][A-Za-z0-9._-]{0,149}$");

    private FileReferences() {
    }

    /** Returns whether {@code filename} is a UUID-prefixed, traversal-free upload name. */
    public static boolean isValidFilename(String filename) {
        return filename != null && FILENAME.matcher(filename).matches() && !filename.contains("..");
    }

    /** Returns whether {@code reference} is a valid {@code /api/files/<filename>} path. */
    public static boolean isValid(String reference) {
        return reference != null
                && reference.startsWith(URL_PREFIX)
                && isValidFilename(reference.substring(URL_PREFIX.length()));
    }
}
