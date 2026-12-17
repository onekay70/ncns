package io.nocode.framework.metadata;

import java.util.List;
import tools.jackson.databind.JsonNode;

/**
 * Incoming JSON blueprint for creating or updating a no-code module.
 *
 * <p>See {@code samples/permohonan-vendor.json} for a complete request body. The optional
 * {@code workflow} object enables the metadata-driven approval workflow engine for the
 * module; when it is absent or {@code enabled} is {@code false}, no workflow is configured
 * and the {@code workflow_status}/{@code workflow_remarks} columns are not exposed.
 */
public record ModuleBlueprint(
        String moduleName,
        String label,
        Boolean softDelete,
        List<FieldBlueprint> fields,
        WorkflowBlueprint workflow) {

    /** Convenience constructor for blueprints without an approval workflow. */
    public ModuleBlueprint(
            String moduleName,
            String label,
            Boolean softDelete,
            List<FieldBlueprint> fields) {
        this(moduleName, label, softDelete, fields, null);
    }

    /**
     * Field definition inside a module blueprint.
     *
     * @param type one of {@code string, text, integer, decimal, boolean, date, datetime, jsonb, file, image, relation}
     * @param defaultValue typed JSON default, validated against {@code type}
     * @param maxLength only for {@code string} and {@code text}; ignored for other types
     * @param options optional JSON array of UI choices (scalars or {"value","label"} objects)
     * @param relationModule target module name; required only for {@code relation} fields
     * @param relationDisplayField optional {@code string}/{@code text} field of {@code relationModule}
     *     used as the dropdown label and table display value; defaults to the target module's
     *     first string/text field
     */
    public record FieldBlueprint(
            String name,
            String label,
            String type,
            Boolean required,
            Boolean unique,
            JsonNode defaultValue,
            Integer maxLength,
            JsonNode options,
            String relationModule,
            String relationDisplayField) {}

    /**
     * Optional approval workflow definition.
     *
     * @param enabled defaults to {@code true} when the object is present
     * @param initialStatus status assigned to newly created records; defaults to {@code DRAFT}
     * @param transitions state-machine transitions permitted by the workflow
     */
    public record WorkflowBlueprint(
            Boolean enabled,
            String initialStatus,
            List<TransitionBlueprint> transitions) {}

    /**
     * One workflow transition.
     *
     * @param action unique action code sent to {@code POST /api/data/{module}/{id}/transition}
     * @param label human-readable button label
     * @param from required current {@code workflow_status}
     * @param to status applied when the transition succeeds
     * @param allowedRoles role codes permitted to perform the action
     * @param requireRemarks when {@code true}, remarks must be supplied
     * @param notifications optional email/webhook alerts dispatched after the transition commits
     */
    public record TransitionBlueprint(
            String action,
            String label,
            String from,
            String to,
            List<String> allowedRoles,
            Boolean requireRemarks,
            TransitionNotifications notifications) {

        /** Convenience constructor for transitions without notification hooks. */
        public TransitionBlueprint(
                String action,
                String label,
                String from,
                String to,
                List<String> allowedRoles,
                Boolean requireRemarks) {
            this(action, label, from, to, allowedRoles, requireRemarks, null);
        }
    }

    /**
     * Optional notification hooks attached to one workflow transition.
     *
     * <p>When the transition commits, active users with a non-blank email address who hold any
     * role in {@code notifyRoles} receive an email (only when {@code spring.mail.host} is
     * configured), and {@code webhookUrl}, when present, receives a JSON POST. Each delivery
     * attempt is recorded in {@code _sys_audit_logs}.
     *
     * @param notifyRoles role codes whose active users receive the email alert
     * @param webhookUrl absolute {@code http(s)} URL that receives a JSON POST
     */
    public record TransitionNotifications(
            List<String> notifyRoles,
            String webhookUrl) {

        public TransitionNotifications {
            notifyRoles = notifyRoles == null ? List.of() : List.copyOf(notifyRoles);
        }
    }
}
