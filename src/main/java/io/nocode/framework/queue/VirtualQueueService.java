package io.nocode.framework.queue;

import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.locks.ReentrantLock;
import java.util.regex.Pattern;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * In-memory Virtual Waiting Room / FIFO queue.
 *
 * <p>Every visitor is identified by an opaque random token stored in the HttpOnly cookie
 * {@code NCNS_Q_TOKEN}. At most {@code app.queue.max-active-users} tokens are
 * <em>active</em> at once; everyone else waits in arrival order (first in, first out) until
 * a seat frees up. An active seat expires after {@code app.queue.session-timeout-minutes}
 * of inactivity (each gated request or status poll slides the expiry forward), and a waiting
 * entry that stops polling for the same period loses its place.
 *
 * <p>All state lives in this JVM and is guarded by a single lock: it disappears on restart
 * and is not shared between instances. Deployments with several instances need sticky
 * sessions, or should leave the queue disabled.
 */
@Component
public class VirtualQueueService {

    /** HttpOnly cookie that carries a visitor's queue token. */
    public static final String COOKIE_NAME = "NCNS_Q_TOKEN";

    /** How often waiting visitors should poll {@code GET /api/queue/status}. */
    public static final int POLL_INTERVAL_SECONDS = 5;

    private static final Pattern TOKEN_PATTERN = Pattern.compile("^[A-Za-z0-9_-]{16,128}$");

    private static final int TOKEN_BYTES = 24;

    private final boolean enabled;

    private final int maxActiveUsers;

    private final Duration sessionTimeout;

    private final Clock clock;

    private final SecureRandom random = new SecureRandom();

    private final ReentrantLock lock = new ReentrantLock();

    /** Active seats keyed by token. Guarded by {@link #lock}. */
    private final Map<String, ActiveSession> active = new HashMap<>();

    /** Waiting visitors in arrival order (insertion order = FIFO). Guarded by {@link #lock}. */
    private final LinkedHashMap<String, WaitingSession> waiting = new LinkedHashMap<>();

    @Autowired
    public VirtualQueueService(
            @Value("${app.queue.enabled:false}") boolean enabled,
            @Value("${app.queue.max-active-users:200}") int maxActiveUsers,
            @Value("${app.queue.session-timeout-minutes:10}") long sessionTimeoutMinutes,
            ObjectProvider<Clock> clockProvider) {
        this(enabled, maxActiveUsers, Duration.ofMinutes(sessionTimeoutMinutes),
                clockProvider.getIfAvailable(Clock::systemUTC));
    }

    VirtualQueueService(boolean enabled, int maxActiveUsers, Duration sessionTimeout, Clock clock) {
        if (maxActiveUsers < 1) {
            throw new IllegalArgumentException("app.queue.max-active-users must be at least 1");
        }
        if (sessionTimeout == null || sessionTimeout.isZero() || sessionTimeout.isNegative()) {
            throw new IllegalArgumentException("app.queue.session-timeout-minutes must be at least 1");
        }
        this.enabled = enabled;
        this.maxActiveUsers = maxActiveUsers;
        this.sessionTimeout = sessionTimeout;
        this.clock = clock == null ? Clock.systemUTC() : clock;
    }

    public boolean isEnabled() {
        return enabled;
    }

    public int getMaxActiveUsers() {
        return maxActiveUsers;
    }

    public Duration getSessionTimeout() {
        return sessionTimeout;
    }

    /**
     * Admits, touches or queues the visitor identified by {@code presentedToken}.
     *
     * <p>When the queue is disabled the visitor is always admitted and no token is issued.
     * When enabled: an active token slides its expiry; otherwise the token joins (or keeps
     * its place in) the FIFO queue and free seats are handed to the visitors at the front.
     *
     * @param presentedToken raw cookie value from the request, or {@code null}
     * @return the decision, the token to store in the cookie (may be newly generated) and a
     *         snapshot of the queue
     */
    public QueueDecision evaluate(String presentedToken) {
        if (!enabled) {
            return new QueueDecision(true, null, false, disabledStatus());
        }
        String token = normalizeToken(presentedToken);
        lock.lock();
        try {
            Instant now = clock.instant();
            prune(now);
            boolean created = false;
            if (token == null) {
                token = newToken();
                created = true;
            }
            if (active.containsKey(token)) {
                active.put(token, new ActiveSession(now.plus(sessionTimeout)));
                return new QueueDecision(true, token, true, admittedStatus(now));
            }
            // Re-putting an existing key keeps its original FIFO position and refreshes lastSeen.
            waiting.put(token, new WaitingSession(now));
            admitFromQueue(now);
            if (active.containsKey(token)) {
                return new QueueDecision(true, token, true, admittedStatus(now));
            }
            return new QueueDecision(false, token, created, waitingStatus(token, now));
        } finally {
            lock.unlock();
        }
    }

    /** Number of visitors currently holding an active seat (for tests and diagnostics). */
    public int activeCount() {
        lock.lock();
        try {
            prune(clock.instant());
            return active.size();
        } finally {
            lock.unlock();
        }
    }

    /** Number of visitors currently waiting in the queue (for tests and diagnostics). */
    public int waitingCount() {
        lock.lock();
        try {
            prune(clock.instant());
            return waiting.size();
        } finally {
            lock.unlock();
        }
    }

    private void prune(Instant now) {
        active.entrySet().removeIf(entry -> !entry.getValue().expiresAt().isAfter(now));
        waiting.entrySet().removeIf(entry -> !entry.getValue().lastSeen().plus(sessionTimeout).isAfter(now));
    }

    private void admitFromQueue(Instant now) {
        Iterator<Map.Entry<String, WaitingSession>> iterator = waiting.entrySet().iterator();
        while (active.size() < maxActiveUsers && iterator.hasNext()) {
            Map.Entry<String, WaitingSession> next = iterator.next();
            iterator.remove();
            active.put(next.getKey(), new ActiveSession(now.plus(sessionTimeout)));
        }
    }

    private QueueStatus disabledStatus() {
        return new QueueStatus(false, true, "DISABLED", null, 0, 0, 0, maxActiveUsers, 0,
                POLL_INTERVAL_SECONDS, sessionTimeout.toSeconds());
    }

    private QueueStatus admittedStatus(Instant now) {
        return new QueueStatus(true, true, "ADMITTED", null, 0, waiting.size(), active.size(),
                maxActiveUsers, 0, POLL_INTERVAL_SECONDS, sessionTimeout.toSeconds());
    }

    private QueueStatus waitingStatus(String token, Instant now) {
        int position = 0;
        int index = 0;
        for (String key : waiting.keySet()) {
            index++;
            if (key.equals(token)) {
                position = index;
                break;
            }
        }
        if (position == 0) {
            // Should be unreachable: the token was just put into the waiting map.
            position = waiting.size();
        }
        int ahead = Math.max(0, position - 1);
        return new QueueStatus(true, false, "WAITING", position, ahead, waiting.size(),
                active.size(), maxActiveUsers, estimateWaitSeconds(position),
                POLL_INTERVAL_SECONDS, sessionTimeout.toSeconds());
    }

    /**
     * Rough wait estimate: position multiplied by the steady-state time per seat
     * ({@code sessionTimeout / maxActiveUsers}), never less than one poll interval.
     */
    private long estimateWaitSeconds(int position) {
        double seconds = (double) position * sessionTimeout.toSeconds() / maxActiveUsers;
        return Math.max(POLL_INTERVAL_SECONDS, (long) Math.ceil(seconds));
    }

    private String normalizeToken(String raw) {
        if (raw == null) {
            return null;
        }
        String trimmed = raw.trim();
        return TOKEN_PATTERN.matcher(trimmed).matches() ? trimmed : null;
    }

    private String newToken() {
        byte[] bytes = new byte[TOKEN_BYTES];
        random.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private record ActiveSession(Instant expiresAt) {}

    private record WaitingSession(Instant lastSeen) {}
}
