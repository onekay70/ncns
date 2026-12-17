package io.nocode.framework.security;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Locale;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * In-memory brute-force guard for {@code POST /api/auth/login}.
 *
 * <p>Failures are tracked per (client IP, normalized username) pair. Once
 * {@code app.security.login.max-failed-attempts} consecutive failures occur within
 * {@code app.security.login.block-duration}, further attempts for that pair are rejected
 * for the same duration. A successful login clears the pair's counter, and stale entries
 * are purged opportunistically. State is intentionally per-instance and disappears on
 * restart; deployments with several instances need sticky sessions or an external store
 * if they want cluster-wide limits.
 */
@Component
public class LoginRateLimiter {

    private static final int CLEANUP_EVERY = 256;

    private static final int CLEANUP_THRESHOLD = 1024;

    private final int maxFailedAttempts;

    private final Duration blockDuration;

    private final Clock clock;

    private final ConcurrentHashMap<String, Attempt> attempts = new ConcurrentHashMap<>();

    private final AtomicLong operations = new AtomicLong();

    @Autowired
    public LoginRateLimiter(
            @Value("${app.security.login.max-failed-attempts:5}") int maxFailedAttempts,
            @Value("${app.security.login.block-duration:15m}") Duration blockDuration) {
        this(maxFailedAttempts, blockDuration, Clock.systemUTC());
    }

    LoginRateLimiter(int maxFailedAttempts, Duration blockDuration, Clock clock) {
        if (maxFailedAttempts < 1) {
            throw new IllegalArgumentException("app.security.login.max-failed-attempts must be at least 1");
        }
        if (blockDuration == null || blockDuration.isNegative() || blockDuration.isZero()) {
            throw new IllegalArgumentException("app.security.login.block-duration must be a positive duration");
        }
        this.maxFailedAttempts = maxFailedAttempts;
        this.blockDuration = blockDuration;
        this.clock = clock == null ? Clock.systemUTC() : clock;
    }

    /**
     * Rejects a login attempt while the pair is blocked.
     *
     * @throws TooManyRequestsException with the remaining wait in seconds
     */
    public void checkAllowed(String clientIp, String username) {
        Attempt attempt = attempts.get(key(clientIp, username));
        if (attempt == null) {
            return;
        }
        Instant now = clock.instant();
        if (attempt.blockedUntil() != null && attempt.blockedUntil().isAfter(now)) {
            throw new TooManyRequestsException(secondsUntil(now, attempt.blockedUntil()));
        }
        maybeCleanup(now);
    }

    /** Records a failed login for the pair and starts a block when the threshold is reached. */
    public void recordFailure(String clientIp, String username) {
        Instant now = clock.instant();
        attempts.compute(key(clientIp, username), (ignored, existing) -> {
            if (existing != null && existing.blockedUntil() != null && existing.blockedUntil().isAfter(now)) {
                return existing;
            }
            int failures = 1;
            if (existing != null
                    && existing.lastFailure() != null
                    && now.isBefore(existing.lastFailure().plus(blockDuration))) {
                failures = existing.failures() + 1;
            }
            Instant blockedUntil = failures >= maxFailedAttempts ? now.plus(blockDuration) : null;
            return new Attempt(failures, blockedUntil, now);
        });
        maybeCleanup(now);
    }

    /** Clears the pair's failure history after a successful login. */
    public void reset(String clientIp, String username) {
        attempts.remove(key(clientIp, username));
    }

    private static String key(String clientIp, String username) {
        String ip = clientIp == null ? "" : clientIp.trim();
        String normalizedUsername = username == null ? "" : username.trim().toLowerCase(Locale.ROOT);
        return ip + '\u0000' + normalizedUsername;
    }

    private static long secondsUntil(Instant now, Instant until) {
        long millis = Duration.between(now, until).toMillis();
        return Math.max(1, (millis + 999) / 1000);
    }

    private void maybeCleanup(Instant now) {
        long operation = operations.incrementAndGet();
        if (attempts.size() < CLEANUP_THRESHOLD && operation % CLEANUP_EVERY != 0) {
            return;
        }
        attempts.entrySet().removeIf(entry -> {
            Attempt attempt = entry.getValue();
            if (attempt.blockedUntil() != null && attempt.blockedUntil().isAfter(now)) {
                return false;
            }
            return attempt.lastFailure() == null
                    || now.isAfter(attempt.lastFailure().plus(blockDuration));
        });
    }

    private record Attempt(int failures, Instant blockedUntil, Instant lastFailure) {}
}
