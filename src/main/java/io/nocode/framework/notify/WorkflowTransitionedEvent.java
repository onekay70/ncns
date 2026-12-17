package io.nocode.framework.notify;

import java.time.Instant;
import java.util.List;

/**
 * Published inside the workflow transition transaction and handled after commit so that
 * notification delivery can never roll back or fail the transition itself.
 */
public record WorkflowTransitionedEvent(
        String moduleName,
        String moduleLabel,
        long recordId,
        String action,
        String transitionLabel,
        String fromStatus,
        String toStatus,
        String remarks,
        List<String> notifyRoles,
        String webhookUrl,
        String performedBy,
        String ipAddress,
        Instant occurredAt) {

    public WorkflowTransitionedEvent {
        notifyRoles = notifyRoles == null ? List.of() : List.copyOf(notifyRoles);
    }

    public boolean hasNotifications() {
        return !notifyRoles.isEmpty() || (webhookUrl != null && !webhookUrl.isBlank());
    }
}
