package io.nocode.framework.queue;

/**
 * Result of {@link VirtualQueueService#evaluate(String)}.
 *
 * @param admitted whether the visitor may pass through to the workspace
 * @param token queue token to keep in the {@code NCNS_Q_TOKEN} cookie ({@code null} when
 *        the queue is disabled)
 * @param setCookie whether the response should (re)issue the token cookie
 * @param status snapshot of the queue for this visitor
 */
public record QueueDecision(boolean admitted, String token, boolean setCookie, QueueStatus status) {}
