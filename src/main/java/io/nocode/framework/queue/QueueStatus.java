package io.nocode.framework.queue;

/**
 * Snapshot returned by {@link VirtualQueueService#evaluate(String)} and serialized by
 * {@code GET /api/queue/status} (and inside the 429 waiting-room problem body).
 *
 * @param enabled whether the waiting room is switched on ({@code app.queue.enabled})
 * @param admitted whether this visitor may enter the workspace
 * @param status {@code DISABLED}, {@code ADMITTED} or {@code WAITING}
 * @param position 1-based place in the queue while waiting, {@code null} once admitted
 * @param ahead number of visitors ahead of this one while waiting, {@code 0} once admitted
 * @param queueLength number of visitors currently waiting
 * @param activeUsers number of visitors currently holding an active seat
 * @param maxActiveUsers configured capacity ({@code app.queue.max-active-users})
 * @param estimatedWaitSeconds rough wait estimate in seconds ({@code 0} once admitted)
 * @param pollIntervalSeconds how often the waiting room page polls the status endpoint
 * @param sessionTimeoutSeconds inactivity timeout of an active seat, in seconds
 */
public record QueueStatus(
        boolean enabled,
        boolean admitted,
        String status,
        Integer position,
        Integer ahead,
        int queueLength,
        int activeUsers,
        int maxActiveUsers,
        long estimatedWaitSeconds,
        int pollIntervalSeconds,
        long sessionTimeoutSeconds) {}
