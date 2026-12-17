package io.nocode.framework.security;

/**
 * Raised when a client IP/username pair is temporarily blocked after repeated failed
 * {@code POST /api/auth/login} attempts.
 */
public class TooManyRequestsException extends RuntimeException {

    private final long retryAfterSeconds;

    public TooManyRequestsException(long retryAfterSeconds) {
        super("Too many failed login attempts. Try again in "
                + humanDuration(Math.max(1, retryAfterSeconds)) + ".");
        this.retryAfterSeconds = Math.max(1, retryAfterSeconds);
    }

    /** Seconds the caller should wait before retrying, for the {@code Retry-After} header. */
    public long getRetryAfterSeconds() {
        return retryAfterSeconds;
    }

    private static String humanDuration(long seconds) {
        if (seconds < 60) {
            return seconds + (seconds == 1 ? " second" : " seconds");
        }
        long minutes = (seconds + 59) / 60;
        return minutes + (minutes == 1 ? " minute" : " minutes");
    }
}
