package io.nocode.framework.metadata;

import java.math.BigDecimal;
import java.net.URI;
import java.net.URISyntaxException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.StringNode;

/**
 * Validates and normalizes module blueprints before any metadata write or DDL runs.
 *
 * <p>Every table and column name must match {@value #IDENTIFIER_REGEX}. Relation targets
 * must also produce an {@code app_}-prefixed table within PostgreSQL's 63-byte limit.
 */
final class ModuleBlueprintValidator {

    static final String IDENTIFIER_REGEX = "^[a-z][a-z0-9_]{1,50}$";

    static final Pattern IDENTIFIER_PATTERN = Pattern.compile(IDENTIFIER_REGEX);

    static final String TABLE_PREFIX = "app_";

    /** The strict identifier regex caps every validated name at 51 characters. */
    static final int MAX_IDENTIFIER_LENGTH = 51;

    static final int MAX_FIELDS = 200;

    static final int MAX_OPTIONS = 500;

    static final int MAX_STRING_LENGTH = 10_000;

    static final int DEFAULT_STRING_LENGTH = 255;

    static final int MAX_LABEL_LENGTH = 160;

    static final int MAX_WORKFLOW_TRANSITIONS = 50;

    static final String STATE_REGEX = "^[A-Z][A-Z0-9_]{0,49}$";

    static final Pattern STATE_PATTERN = Pattern.compile(STATE_REGEX);

    static final Pattern ROLE_CODE_PATTERN = Pattern.compile("^[A-Za-z][A-Za-z0-9_]{0,63}$");

    static final int MAX_NOTIFY_ROLES = 20;

    static final int MAX_WEBHOOK_URL_LENGTH = 2048;

    static final String DEFAULT_INITIAL_STATUS = "DRAFT";

    private static final Pattern DECIMAL_PATTERN = Pattern.compile("^-?[0-9]+(?:\\.[0-9]+)?$");

    private static final BigDecimal INTEGER_MIN = BigDecimal.valueOf(Integer.MIN_VALUE);

    private static final BigDecimal INTEGER_MAX = BigDecimal.valueOf(Integer.MAX_VALUE);

    private static final BigDecimal DECIMAL_LIMIT = new BigDecimal("1E+1000");

    private static final int MAX_DECIMAL_FRACTION_DIGITS = 1000;

    private static final Set<String> RESERVED_COLUMN_NAMES = Set.of(
            "id", "created_at", "updated_at", "deleted_at",
            "workflow_status", "workflow_remarks",
            "ctid", "xmin", "xmax", "cmin", "cmax", "tableoid");

    private static final JsonNodeFactory NODES = JsonNodeFactory.instance;

    private ModuleBlueprintValidator() {
    }

    static ValidatedModuleBlueprint validate(ModuleBlueprint blueprint) {
        if (blueprint == null) {
            throw new BlueprintValidationException(List.of("request body is required"));
        }

        List<String> errors = new ArrayList<>();
        String moduleName = blueprint.moduleName();
        String moduleProblem = moduleNameProblem(moduleName);
        if (moduleProblem != null) {
            errors.add(moduleProblem);
        }

        String label = validateLabel(blueprint.label(), "label", errors);
        if (blueprint.softDelete() == null) {
            errors.add("softDelete is required and must be true or false");
        }

        List<ModuleBlueprint.FieldBlueprint> rawFields = blueprint.fields();
        if (rawFields == null) {
            errors.add("fields is required");
            rawFields = List.of();
        } else if (rawFields.isEmpty()) {
            errors.add("fields must contain at least one field");
        } else if (rawFields.size() > MAX_FIELDS) {
            errors.add("fields must contain at most " + MAX_FIELDS + " entries");
        }

        List<ValidatedField> fields = new ArrayList<>();
        Set<String> seenNames = new HashSet<>();
        for (int i = 0; i < rawFields.size(); i++) {
            String path = "fields[" + i + "]";
            ModuleBlueprint.FieldBlueprint raw = rawFields.get(i);
            if (raw == null) {
                errors.add(path + " must not be null");
                continue;
            }

            String name = raw.name();
            String nameProblem = fieldNameProblem(name);
            if (nameProblem != null) {
                errors.add(path + ".name: " + nameProblem);
            } else if (!seenNames.add(name)) {
                errors.add(path + ".name: duplicate field name '" + name + "'");
            }

            String fieldLabel = validateLabel(raw.label(), path + ".label", errors);

            FieldType type = null;
            if (raw.type() == null || raw.type().isBlank()) {
                errors.add(path + ".type: is required");
            } else {
                type = FieldType.fromJson(raw.type()).orElse(null);
                if (type == null) {
                    errors.add(path + ".type: must be one of " + FieldType.allowedJsonValues());
                }
            }

            if (type == FieldType.JSONB && Boolean.TRUE.equals(raw.unique())) {
                errors.add(path + ".unique: not supported for jsonb fields; keep JSONB fields non-unique and use a scalar field for uniqueness");
            }

            Integer maxLength = raw.maxLength();
            Integer effectiveMaxLength = null;
            if (maxLength != null && type != null) {
                if (type != FieldType.STRING && type != FieldType.TEXT) {
                    errors.add(path + ".maxLength: only allowed for string and text fields");
                } else if (maxLength < 1 || maxLength > MAX_STRING_LENGTH) {
                    errors.add(path + ".maxLength: must be between 1 and " + MAX_STRING_LENGTH);
                }
            }
            if (type == FieldType.STRING) {
                effectiveMaxLength = maxLength == null ? DEFAULT_STRING_LENGTH : maxLength;
            } else if (type == FieldType.TEXT) {
                effectiveMaxLength = maxLength;
            }

            ArrayNode options = NODES.arrayNode();
            JsonNode rawOptions = raw.options();
            if (rawOptions != null && !rawOptions.isNull()) {
                if (!rawOptions.isArray()) {
                    errors.add(path + ".options: must be a JSON array");
                } else if (rawOptions.size() > MAX_OPTIONS) {
                    errors.add(path + ".options: must contain at most " + MAX_OPTIONS + " entries");
                } else if (type == FieldType.RELATION && !rawOptions.isEmpty()) {
                    errors.add(path + ".options: not allowed for relation fields");
                } else if (type != null && type.isFileReference() && !rawOptions.isEmpty()) {
                    errors.add(path + ".options: not allowed for " + type.jsonValue() + " fields");
                } else {
                    options = (ArrayNode) rawOptions.deepCopy();
                }
            }

            JsonNode defaultValue = null;
            JsonNode rawDefault = raw.defaultValue();
            if (rawDefault != null && !rawDefault.isNull() && type != null) {
                if (type == FieldType.RELATION || type.isFileReference()) {
                    errors.add(path + ".defaultValue: not allowed for " + type.jsonValue() + " fields");
                } else {
                    defaultValue = normalizeDefault(
                            type, rawDefault, effectiveMaxLength, path + ".defaultValue", errors);
                }
            }

            String relationModule = null;
            String rawRelationModule = raw.relationModule();
            if (type == FieldType.RELATION) {
                if (rawRelationModule == null || rawRelationModule.isBlank()) {
                    errors.add(path + ".relationModule: is required when type is relation");
                } else {
                    String relationProblem = moduleNameProblem(rawRelationModule);
                    if (relationProblem != null) {
                        errors.add(path + ".relationModule: " + relationProblem);
                    } else {
                        relationModule = rawRelationModule;
                    }
                }
            } else if (type != null && rawRelationModule != null && !rawRelationModule.isBlank()) {
                errors.add(path + ".relationModule: only allowed when type is relation");
            }

            String relationDisplayField = null;
            String rawDisplayField = raw.relationDisplayField();
            if (type == FieldType.RELATION) {
                if (rawDisplayField != null && !rawDisplayField.isBlank()) {
                    String displayProblem = fieldNameProblem(rawDisplayField);
                    if (displayProblem != null) {
                        errors.add(path + ".relationDisplayField: " + displayProblem);
                    } else {
                        relationDisplayField = rawDisplayField;
                    }
                }
            } else if (type != null && rawDisplayField != null && !rawDisplayField.isBlank()) {
                errors.add(path + ".relationDisplayField: only allowed when type is relation");
            }

            if (nameProblem == null && fieldLabel != null && type != null) {
                fields.add(new ValidatedField(
                        name,
                        fieldLabel,
                        type,
                        Boolean.TRUE.equals(raw.required()),
                        Boolean.TRUE.equals(raw.unique()),
                        defaultValue,
                        maxLength,
                        options,
                        relationModule,
                        relationDisplayField));
            }
        }

        ValidatedWorkflow workflow = validateWorkflow(blueprint.workflow(), errors);

        if (!errors.isEmpty()) {
            throw new BlueprintValidationException(errors);
        }

        return new ValidatedModuleBlueprint(
                moduleName,
                TABLE_PREFIX + moduleName,
                label,
                blueprint.softDelete(),
                List.copyOf(fields),
                workflow);
    }

    /**
     * Validates the optional approval workflow block. Returns {@code null} when the workflow is
     * absent or explicitly disabled; errors are appended to {@code errors}.
     */
    private static ValidatedWorkflow validateWorkflow(
            ModuleBlueprint.WorkflowBlueprint raw,
            List<String> errors) {
        if (raw == null || Boolean.FALSE.equals(raw.enabled())) {
            return null;
        }
        int errorsBefore = errors.size();

        String initialStatus = DEFAULT_INITIAL_STATUS;
        if (raw.initialStatus() != null) {
            if (!STATE_PATTERN.matcher(raw.initialStatus()).matches()) {
                errors.add("workflow.initialStatus: must match " + STATE_REGEX);
            } else {
                initialStatus = raw.initialStatus();
            }
        }

        List<ModuleBlueprint.TransitionBlueprint> rawTransitions = raw.transitions();
        List<ValidatedTransition> transitions = new ArrayList<>();
        if (rawTransitions == null || rawTransitions.isEmpty()) {
            errors.add("workflow.transitions: must contain at least one transition when workflow is enabled");
        } else if (rawTransitions.size() > MAX_WORKFLOW_TRANSITIONS) {
            errors.add("workflow.transitions: must contain at most " + MAX_WORKFLOW_TRANSITIONS + " transitions");
        } else {
            Set<String> seenActions = new HashSet<>();
            for (int i = 0; i < rawTransitions.size(); i++) {
                String path = "workflow.transitions[" + i + "]";
                ModuleBlueprint.TransitionBlueprint rawTransition = rawTransitions.get(i);
                if (rawTransition == null) {
                    errors.add(path + " must not be null");
                    continue;
                }
                boolean valid = true;

                String action = rawTransition.action();
                if (action == null || action.isBlank()) {
                    errors.add(path + ".action: is required");
                    valid = false;
                } else if (!STATE_PATTERN.matcher(action).matches()) {
                    errors.add(path + ".action: must match " + STATE_REGEX);
                    valid = false;
                } else if (!seenActions.add(action)) {
                    errors.add(path + ".action: duplicate action '" + action + "'");
                    valid = false;
                }

                String label = validateLabel(rawTransition.label(), path + ".label", errors);
                if (label == null) {
                    valid = false;
                }

                String from = rawTransition.from();
                if (from == null || !STATE_PATTERN.matcher(from).matches()) {
                    errors.add(path + ".from: must match " + STATE_REGEX);
                    valid = false;
                }

                String to = rawTransition.to();
                if (to == null || !STATE_PATTERN.matcher(to).matches()) {
                    errors.add(path + ".to: must match " + STATE_REGEX);
                    valid = false;
                }
                if (from != null && to != null && STATE_PATTERN.matcher(from).matches()
                        && STATE_PATTERN.matcher(to).matches() && from.equals(to)) {
                    errors.add(path + ".to: must differ from from");
                    valid = false;
                }

                List<String> allowedRoles = new ArrayList<>();
                List<String> rawRoles = rawTransition.allowedRoles();
                if (rawRoles == null || rawRoles.isEmpty()) {
                    errors.add(path + ".allowedRoles: must contain at least one role code");
                    valid = false;
                } else {
                    Set<String> seenRoles = new HashSet<>();
                    for (String role : rawRoles) {
                        if (role == null || !ROLE_CODE_PATTERN.matcher(role).matches()) {
                            errors.add(path + ".allowedRoles: '" + role
                                    + "' must match ^[A-Za-z][A-Za-z0-9_]{0,63}$");
                            valid = false;
                        } else if (!seenRoles.add(role)) {
                            errors.add(path + ".allowedRoles: duplicate role '" + role + "'");
                            valid = false;
                        } else {
                            allowedRoles.add(role);
                        }
                    }
                }

                ValidatedNotifications notifications = validateTransitionNotifications(
                        rawTransition.notifications(), path, errors);
                if (notifications == null && rawTransition.notifications() != null) {
                    valid = false;
                }

                if (valid) {
                    transitions.add(new ValidatedTransition(
                            action,
                            label,
                            from,
                            to,
                            List.copyOf(allowedRoles),
                            Boolean.TRUE.equals(rawTransition.requireRemarks()),
                            notifications));
                }
            }
        }

        if (errors.size() > errorsBefore) {
            return null;
        }
        return new ValidatedWorkflow(initialStatus, List.copyOf(transitions));
    }

    /**
     * Validates optional notification hooks on one workflow transition. Returns {@code null}
     * when no hooks are configured, otherwise the normalized role codes and webhook URL.
     */
    private static ValidatedNotifications validateTransitionNotifications(
            ModuleBlueprint.TransitionNotifications raw,
            String path,
            List<String> errors) {
        if (raw == null) {
            return null;
        }
        int errorsBefore = errors.size();
        String notifyPath = path + ".notifications.notifyRoles";
        List<String> notifyRoles = new ArrayList<>();
        List<String> rawRoles = raw.notifyRoles();
        if (rawRoles != null) {
            if (rawRoles.size() > MAX_NOTIFY_ROLES) {
                errors.add(notifyPath + ": must contain at most " + MAX_NOTIFY_ROLES + " role codes");
            } else {
                Set<String> seenRoles = new HashSet<>();
                for (String role : rawRoles) {
                    if (role == null || !ROLE_CODE_PATTERN.matcher(role).matches()) {
                        errors.add(notifyPath + ": '" + role
                                + "' must match ^[A-Za-z][A-Za-z0-9_]{0,63}$");
                    } else if (!seenRoles.add(role)) {
                        errors.add(notifyPath + ": duplicate role '" + role + "'");
                    } else {
                        notifyRoles.add(role);
                    }
                }
            }
        }

        String webhookUrl = null;
        String rawUrl = raw.webhookUrl();
        if (rawUrl != null) {
            String trimmed = rawUrl.trim();
            String problem = webhookUrlProblem(trimmed);
            if (problem != null) {
                errors.add(path + ".notifications.webhookUrl: " + problem);
            } else {
                webhookUrl = trimmed;
            }
        }

        boolean hadInput = (rawRoles != null && !rawRoles.isEmpty())
                || (rawUrl != null && !rawUrl.isBlank());
        if (!hadInput) {
            errors.add(path + ".notifications: must configure notifyRoles or webhookUrl");
        }
        if (errors.size() > errorsBefore) {
            return null;
        }
        return new ValidatedNotifications(List.copyOf(notifyRoles), webhookUrl);
    }

    private static String webhookUrlProblem(String url) {
        if (url == null || url.isEmpty()) {
            return "must be an absolute http(s) URL";
        }
        if (url.codePointCount(0, url.length()) > MAX_WEBHOOK_URL_LENGTH) {
            return "must be at most " + MAX_WEBHOOK_URL_LENGTH + " characters";
        }
        for (int i = 0; i < url.length(); i++) {
            char ch = url.charAt(i);
            if (Character.isWhitespace(ch) || Character.isISOControl(ch)) {
                return "must not contain whitespace or control characters";
            }
        }
        URI uri;
        try {
            uri = new URI(url);
        } catch (URISyntaxException ex) {
            return "must be a valid absolute http(s) URL";
        }
        String scheme = uri.getScheme();
        if (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme)) {
            return "must use the http or https scheme";
        }
        if (uri.getHost() == null || uri.getHost().isBlank()) {
            return "must include a host";
        }
        if (uri.getUserInfo() != null) {
            return "must not include user information";
        }
        int port = uri.getPort();
        if (port != -1 && (port < 1 || port > 65535)) {
            return "has an invalid port";
        }
        return null;
    }

    /** Validates a module name used in a URL path and returns it unchanged. */
    static String requireModuleName(String moduleName) {
        String problem = moduleNameProblem(moduleName);
        if (problem != null) {
            throw new BlueprintValidationException(List.of(problem));
        }
        return moduleName;
    }

    static boolean isReservedColumnName(String name) {
        return RESERVED_COLUMN_NAMES.contains(name);
    }

    private static String moduleNameProblem(String moduleName) {
        if (moduleName == null || moduleName.isEmpty()) {
            return "moduleName is required";
        }
        if (!IDENTIFIER_PATTERN.matcher(moduleName).matches()) {
            return "moduleName must match " + IDENTIFIER_REGEX;
        }
        if (TABLE_PREFIX.length() + moduleName.length() > MAX_IDENTIFIER_LENGTH) {
            return "moduleName must be at most "
                    + (MAX_IDENTIFIER_LENGTH - TABLE_PREFIX.length())
                    + " characters so app_<moduleName> stays within " + MAX_IDENTIFIER_LENGTH + " characters";
        }
        return null;
    }

    private static String fieldNameProblem(String name) {
        if (name == null || name.isEmpty()) {
            return "is required";
        }
        if (!IDENTIFIER_PATTERN.matcher(name).matches()) {
            return "must match " + IDENTIFIER_REGEX;
        }
        if (RESERVED_COLUMN_NAMES.contains(name)) {
            return "is reserved for an audit/system column and cannot be used";
        }
        return null;
    }

    private static String validateLabel(String rawLabel, String path, List<String> errors) {
        if (rawLabel == null || rawLabel.isBlank()) {
            errors.add(path + " is required and must not be blank");
            return null;
        }
        String label = rawLabel.trim();
        if (label.length() > MAX_LABEL_LENGTH) {
            errors.add(path + " must be at most " + MAX_LABEL_LENGTH + " characters");
            return null;
        }
        return label;
    }

    private static JsonNode normalizeDefault(
            FieldType type,
            JsonNode value,
            Integer effectiveMaxLength,
            String path,
            List<String> errors) {
        return switch (type) {
            case STRING -> normalizeString(value, effectiveMaxLength, path, errors);
            case TEXT -> normalizeString(value, effectiveMaxLength, path, errors);
            case INTEGER -> normalizeInteger(value, path, errors);
            case DECIMAL -> normalizeDecimal(value, path, errors);
            case BOOLEAN -> {
                if (!value.isBoolean()) {
                    errors.add(path + ": must be a JSON boolean");
                    yield null;
                }
                yield NODES.booleanNode(value.booleanValue());
            }
            case DATE -> normalizeDate(value, path, errors);
            case DATETIME -> normalizeDateTime(value, path, errors);
            case JSONB -> validateJsonb(value, path, errors) ? value.deepCopy() : null;
            case FILE, IMAGE, RELATION -> null;
        };
    }

    private static JsonNode normalizeString(JsonNode value, Integer maxLength, String path, List<String> errors) {
        if (!value.isTextual()) {
            errors.add(path + ": must be a JSON string");
            return null;
        }
        String text = value.textValue();
        if (text.indexOf('\0') >= 0) {
            errors.add(path + ": must not contain a NUL character");
            return null;
        }
        if (maxLength != null && text.length() > maxLength) {
            errors.add(path + ": must be at most " + maxLength + " characters");
            return null;
        }
        return StringNode.valueOf(text);
    }

    private static JsonNode normalizeInteger(JsonNode value, String path, List<String> errors) {
        if (!value.isNumber()) {
            errors.add(path + ": must be a JSON integer between " + Integer.MIN_VALUE + " and " + Integer.MAX_VALUE);
            return null;
        }
        try {
            BigDecimal decimal = value.decimalValue();
            if (decimal.stripTrailingZeros().scale() > 0
                    || decimal.compareTo(INTEGER_MIN) < 0
                    || decimal.compareTo(INTEGER_MAX) > 0) {
                errors.add(path + ": must be a JSON integer between " + Integer.MIN_VALUE + " and " + Integer.MAX_VALUE);
                return null;
            }
            return NODES.numberNode(decimal.intValueExact());
        } catch (ArithmeticException | NumberFormatException ex) {
            errors.add(path + ": must be a JSON integer between " + Integer.MIN_VALUE + " and " + Integer.MAX_VALUE);
            return null;
        }
    }

    private static JsonNode normalizeDecimal(JsonNode value, String path, List<String> errors) {
        String rawNumber;
        if (value.isNumber()) {
            try {
                rawNumber = value.decimalValue().toPlainString();
            } catch (RuntimeException ex) {
                errors.add(path + ": must be a finite decimal number");
                return null;
            }
        } else if (value.isTextual()) {
            rawNumber = value.textValue().trim();
        } else {
            errors.add(path + ": must be a JSON number or numeric string");
            return null;
        }

        if (!DECIMAL_PATTERN.matcher(rawNumber).matches()) {
            errors.add(path + ": must be a finite decimal number such as 0, 12.5 or -100.25");
            return null;
        }
        int dot = rawNumber.indexOf('.');
        int integerDigits = (dot < 0 ? rawNumber : rawNumber.substring(0, dot)).replace("-", "").length();
        int fractionDigits = dot < 0 ? 0 : rawNumber.length() - dot - 1;
        if (integerDigits > 1000 || fractionDigits > MAX_DECIMAL_FRACTION_DIGITS) {
            errors.add(path + ": has too many digits for a decimal default");
            return null;
        }

        BigDecimal decimal = new BigDecimal(rawNumber).stripTrailingZeros();
        if (decimal.abs().compareTo(DECIMAL_LIMIT) >= 0) {
            errors.add(path + ": magnitude must be below 1e1000");
            return null;
        }
        return NODES.numberNode(decimal);
    }

    private static JsonNode normalizeDate(JsonNode value, String path, List<String> errors) {
        if (!value.isTextual()) {
            errors.add(path + ": must be an ISO-8601 date string such as 2026-12-16");
            return null;
        }
        try {
            return StringNode.valueOf(LocalDate.parse(value.textValue()).toString());
        } catch (DateTimeParseException ex) {
            errors.add(path + ": must be an ISO-8601 date string such as 2026-12-16");
            return null;
        }
    }

    private static JsonNode normalizeDateTime(JsonNode value, String path, List<String> errors) {
        if (!value.isTextual()) {
            errors.add(path + ": must be an ISO-8601 datetime string");
            return null;
        }
        String text = value.textValue().trim();
        String iso = text.length() > 10 && text.charAt(10) == ' '
                ? text.substring(0, 10) + 'T' + text.substring(11)
                : text;
        try {
            return StringNode.valueOf(OffsetDateTime.parse(iso).toInstant().toString());
        } catch (DateTimeParseException ignored) {
            // Try other ISO representations below.
        }
        try {
            return StringNode.valueOf(ZonedDateTime.parse(iso).toInstant().toString());
        } catch (DateTimeParseException ignored) {
            // Try a local datetime next.
        }
        try {
            return StringNode.valueOf(LocalDateTime.parse(iso).toInstant(ZoneOffset.UTC).toString());
        } catch (DateTimeParseException ignored) {
            errors.add(path + ": must be an ISO-8601 datetime, for example 2026-12-16T08:00:00+07:00 or 2026-12-16T01:00:00Z");
            return null;
        }
    }

    private static boolean validateJsonb(JsonNode value, String path, List<String> errors) {
        if (containsNulEscape(value)) {
            errors.add(path + ": JSONB values must not contain NUL characters");
            return false;
        }
        return true;
    }

    private static boolean containsNulEscape(JsonNode node) {
        if (node.isString()) {
            return node.textValue().indexOf('\0') >= 0;
        }
        if (node.isArray()) {
            for (JsonNode child : node) {
                if (containsNulEscape(child)) {
                    return true;
                }
            }
        } else if (node.isObject()) {
            for (var property : node.properties()) {
                if (property.getKey().indexOf('\0') >= 0 || containsNulEscape(property.getValue())) {
                    return true;
                }
            }
        }
        return false;
    }

    /** Fully validated module blueprint. Only this type reaches metadata writes and DDL. */
    record ValidatedModuleBlueprint(
            String moduleName,
            String tableName,
            String label,
            boolean softDelete,
            List<ValidatedField> fields,
            ValidatedWorkflow workflow) {}

    /** Fully validated field with normalized type, default and options. */
    record ValidatedField(
            String name,
            String label,
            FieldType type,
            boolean required,
            boolean unique,
            JsonNode defaultValue,
            Integer maxLength,
            ArrayNode options,
            String relationModule,
            String relationDisplayField) {}

    /** Fully validated approval workflow, or {@code null} on a blueprint when disabled. */
    record ValidatedWorkflow(String initialStatus, List<ValidatedTransition> transitions) {}

    /** Fully validated workflow transition. */
    record ValidatedTransition(
            String action,
            String label,
            String from,
            String to,
            List<String> allowedRoles,
            boolean requireRemarks,
            ValidatedNotifications notifications) {}

    /** Fully validated notification hooks, or {@code null} on a transition when unset. */
    record ValidatedNotifications(List<String> notifyRoles, String webhookUrl) {

        ValidatedNotifications {
            notifyRoles = notifyRoles == null ? List.of() : List.copyOf(notifyRoles);
        }

        boolean hasAny() {
            return !notifyRoles.isEmpty() || webhookUrl != null;
        }
    }
}
