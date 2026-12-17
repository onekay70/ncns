package io.nocode.framework.metadata;

import java.time.Instant;
import java.util.List;

/**
 * Stored module blueprint as returned by the metadata API.
 *
 * @param moduleName logical module name
 * @param tableName physical PostgreSQL table, always {@code app_<moduleName>}
 * @param softDelete whether the module uses soft deletes; {@code deleted_at} exists in both cases
 * @param fields ordered field definitions
 * @param workflow approval workflow definition, or {@code null} when no workflow is enabled
 */
public record ModuleSchema(
        String moduleName,
        String tableName,
        String label,
        boolean softDelete,
        List<FieldSchema> fields,
        WorkflowSchema workflow,
        Instant createdAt,
        Instant updatedAt) {

    /** Public workflow definition exposed to the data UI and App Studio. */
    public record WorkflowSchema(
            boolean enabled,
            String initialStatus,
            List<TransitionSchema> transitions) {

        public WorkflowSchema {
            transitions = transitions == null ? List.of() : List.copyOf(transitions);
        }
    }

    /** Public workflow transition definition. */
    public record TransitionSchema(
            String action,
            String label,
            String from,
            String to,
            List<String> allowedRoles,
            boolean requireRemarks,
            TransitionNotificationsSchema notifications) {

        public TransitionSchema {
            allowedRoles = allowedRoles == null ? List.of() : List.copyOf(allowedRoles);
        }

        /** Convenience constructor for transitions without notification hooks. */
        public TransitionSchema(
                String action,
                String label,
                String from,
                String to,
                List<String> allowedRoles,
                boolean requireRemarks) {
            this(action, label, from, to, allowedRoles, requireRemarks, null);
        }
    }

    /** Public notification hooks for one workflow transition, or {@code null} when unset. */
    public record TransitionNotificationsSchema(
            List<String> notifyRoles,
            String webhookUrl) {

        public TransitionNotificationsSchema {
            notifyRoles = notifyRoles == null ? List.of() : List.copyOf(notifyRoles);
        }
    }
}
