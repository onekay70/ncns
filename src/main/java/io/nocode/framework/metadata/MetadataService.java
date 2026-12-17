package io.nocode.framework.metadata;

import io.nocode.framework.data.ModuleMetadataCache;
import io.nocode.framework.metadata.DynamicDdlService.DdlSyncResult;
import io.nocode.framework.metadata.ModuleBlueprint.FieldBlueprint;
import io.nocode.framework.metadata.ModuleBlueprintValidator.ValidatedField;
import io.nocode.framework.metadata.ModuleBlueprintValidator.ValidatedModuleBlueprint;
import io.nocode.framework.metadata.ModuleBlueprintValidator.ValidatedNotifications;
import io.nocode.framework.metadata.ModuleBlueprintValidator.ValidatedTransition;
import io.nocode.framework.metadata.ModuleBlueprintValidator.ValidatedWorkflow;
import io.nocode.framework.metadata.ModuleSchema.TransitionNotificationsSchema;
import io.nocode.framework.metadata.ModuleSchema.TransitionSchema;
import io.nocode.framework.metadata.ModuleSchema.WorkflowSchema;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Metadata management for no-code modules.
 *
 * <p>A blueprint is the desired state of a module. Saving it:
 * <ol>
 *   <li>validates the blueprint and resolves relation targets,</li>
 *   <li>rejects removals or storage-affecting changes to existing fields,</li>
 *   <li>synchronizes the physical {@code app_*} table through {@link DynamicDdlService},</li>
 *   <li>upserts {@code _sys_modules}, {@code _sys_fields} and {@code _sys_relations}.</li>
 * </ol>
 * All four steps run in one transaction, so a failed DDL statement rolls back both the
 * physical schema and the metadata. Updates are additive only.
 */
@Service
public class MetadataService {

    private static final Logger log = LoggerFactory.getLogger(MetadataService.class);

    private static final String SELECT_MODULE = """
            SELECT id, module_key, display_name, table_name,
                   settings::text AS settings_json, created_at, updated_at
            FROM _sys_modules
            """;

    private static final String SELECT_FIELD = """
            SELECT module_id, field_key, display_name, data_type, column_name,
                   is_required, is_unique,
                   default_value::text AS default_value_json,
                   validation::text AS validation_json,
                   settings::text AS settings_json,
                   options::text AS options_json
            FROM _sys_fields
            """;

    private static final String UPSERT_MODULE_SQL = """
            INSERT INTO _sys_modules (module_key, display_name, table_name, settings)
            VALUES (
                :moduleKey,
                :label,
                :tableName,
                jsonb_build_object('softDelete', CAST(:softDelete AS boolean))
            )
            ON CONFLICT (module_key) DO UPDATE
            SET display_name = EXCLUDED.display_name,
                settings = COALESCE(_sys_modules.settings, '{}'::jsonb)
                    || jsonb_build_object('softDelete', CAST(:softDelete AS boolean)),
                updated_at = now()
            RETURNING id
            """;

    private static final String UPSERT_FIELD_SQL = """
            INSERT INTO _sys_fields (
                module_id, field_key, display_name, data_type, column_name,
                is_required, is_unique, default_value, options, validation, settings, sort_order
            )
            VALUES (
                :moduleId, :name, :label, :type, :columnName,
                :required, :unique, CAST(:defaultValue AS jsonb), CAST(:options AS jsonb),
                CAST(:validation AS jsonb), CAST(:settings AS jsonb), :sortOrder
            )
            ON CONFLICT (module_id, field_key) DO UPDATE
            SET display_name = EXCLUDED.display_name,
                options = EXCLUDED.options,
                settings = EXCLUDED.settings,
                sort_order = EXCLUDED.sort_order,
                updated_at = now()
            RETURNING id
            """;

    private static final String UPSERT_RELATION_SQL = """
            INSERT INTO _sys_relations (
                relation_key, display_name, source_module_id, source_field_id,
                target_module_id, target_field_id, relation_type, on_delete_action
            )
            VALUES (
                :relationKey, :displayName, :sourceModuleId, :sourceFieldId,
                :targetModuleId, NULL, :relationType, :onDeleteAction
            )
            ON CONFLICT (source_module_id, relation_key) DO UPDATE
            SET display_name = EXCLUDED.display_name,
                source_field_id = EXCLUDED.source_field_id,
                target_module_id = EXCLUDED.target_module_id,
                relation_type = EXCLUDED.relation_type,
                on_delete_action = EXCLUDED.on_delete_action,
                updated_at = now()
            """;

    private static final String SELECT_WORKFLOW = """
            SELECT module_id, initial_status, transitions::text AS transitions_json
            FROM _sys_workflows
            WHERE workflow_key = 'approval' AND is_enabled
            """;

    private static final String UPSERT_WORKFLOW_SQL = """
            INSERT INTO _sys_workflows (
                module_id, workflow_key, display_name, description, trigger_type,
                initial_status, transitions, is_enabled
            )
            VALUES (
                :moduleId, 'approval', :displayName, :description, 'manual',
                :initialStatus, CAST(:transitions AS jsonb), true
            )
            ON CONFLICT (module_id, workflow_key) DO UPDATE
            SET display_name = EXCLUDED.display_name,
                description = EXCLUDED.description,
                initial_status = EXCLUDED.initial_status,
                transitions = EXCLUDED.transitions,
                is_enabled = true,
                updated_at = now()
            """;

    private static final String DISABLE_WORKFLOW_SQL = """
            UPDATE _sys_workflows
            SET is_enabled = false, updated_at = now()
            WHERE module_id = :moduleId AND workflow_key = 'approval' AND is_enabled
            """;

    private final JdbcClient jdbcClient;

    private final DynamicDdlService ddlService;

    private final ObjectMapper objectMapper;

    private final ModuleMetadataCache metadataCache;

    public MetadataService(
            JdbcClient jdbcClient,
            DynamicDdlService ddlService,
            ObjectMapper objectMapper,
            ModuleMetadataCache metadataCache) {
        this.jdbcClient = jdbcClient;
        this.ddlService = ddlService;
        this.objectMapper = objectMapper;
        this.metadataCache = metadataCache;
    }

    /**
     * Creates a module or updates its additive blueprint.
     *
     * @return the persisted module plus whether it was newly created
     */
    @Transactional
    public SaveResult saveModule(ModuleBlueprint blueprint) {
        ValidatedModuleBlueprint desired = ModuleBlueprintValidator.validate(blueprint);
        lockModuleName(desired.moduleName());

        Optional<StoredModule> existingModule = findModule(desired.moduleName());
        List<StoredField> existingFields = existingModule
                .map(module -> loadFields(module.id()))
                .orElse(List.of());

        if (existingModule.isEmpty()) {
            if (ddlService.tableExists(desired.tableName())) {
                throw new ModuleConflictException("Table '" + desired.tableName()
                        + "' already exists but is not registered in metadata. Choose another moduleName "
                        + "or migrate the existing table manually.");
            }
        } else {
            reconcileExisting(existingModule.get(), existingFields, desired);
            validateNewFieldConstraints(existingFields, desired);
        }

        Map<String, UUID> relationTargetIds = new HashMap<>();
        validateRelationTargets(desired, relationTargetIds);

        DdlSyncResult ddl = ddlService.synchronizeTable(desired);

        UUID moduleId = upsertModule(desired);
        for (int i = 0; i < desired.fields().size(); i++) {
            ValidatedField field = desired.fields().get(i);
            UUID fieldId = upsertField(moduleId, field, i);
            if (field.type() == FieldType.RELATION) {
                UUID targetModuleId = field.relationModule().equals(desired.moduleName())
                        ? moduleId
                        : relationTargetIds.get(field.relationModule());
                if (targetModuleId == null) {
                    targetModuleId = findModule(field.relationModule())
                            .map(StoredModule::id)
                            .orElseThrow(() -> new ModuleConflictException(
                                    "Relation target module '" + field.relationModule() + "' disappeared during save"));
                }
                upsertRelation(moduleId, fieldId, targetModuleId, field);
            }
        }
        syncWorkflow(moduleId, desired);

        // The cache must not serve pre-update metadata. Evict now and again after the
        // transaction completes so a concurrent reader cannot keep a stale entry either.
        metadataCache.evict(desired.moduleName());
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCompletion(int status) {
                    metadataCache.evict(desired.moduleName());
                }
            });
        }

        boolean created = existingModule.isEmpty();
        log.info("Module '{}' {}: table '{}' ({} fields, {} DDL statements executed)",
                desired.moduleName(), created ? "created" : "updated", ddl.tableName(),
                desired.fields().size(), ddl.statements().size());

        return new SaveResult(getModule(desired.moduleName()), created);
    }

    /** Lists every registered module with its ordered fields. */
    @Transactional(readOnly = true)
    public List<ModuleSchema> listModules() {
        List<StoredModule> modules = jdbcClient.sql(SELECT_MODULE + " ORDER BY module_key")
                .query(this::mapModule)
                .list();
        if (modules.isEmpty()) {
            return List.of();
        }
        Map<UUID, List<StoredField>> fieldsByModule = loadAllFields().stream()
                .collect(Collectors.groupingBy(
                        StoredField::moduleId, LinkedHashMap::new, Collectors.toList()));
        Map<UUID, WorkflowSchema> workflowsByModule = loadAllWorkflows().stream()
                .collect(Collectors.toMap(
                        StoredWorkflow::moduleId,
                        StoredWorkflow::schema,
                        (left, right) -> left,
                        LinkedHashMap::new));
        return modules.stream()
                .map(module -> toSchema(
                        module,
                        fieldsByModule.getOrDefault(module.id(), List.of()),
                        workflowsByModule.get(module.id())))
                .toList();
    }

    /** Returns one module schema or throws {@link ModuleNotFoundException}. */
    @Transactional(readOnly = true)
    public ModuleSchema getModule(String moduleName) {
        String name = ModuleBlueprintValidator.requireModuleName(moduleName);
        StoredModule module = findModule(name)
                .orElseThrow(() -> new ModuleNotFoundException(name));
        return toSchema(module, loadFields(module.id()), loadWorkflow(module.id()));
    }

    private void lockModuleName(String moduleName) {
        // Serializes concurrent blueprint saves for the same module until commit/rollback.
        jdbcClient.sql("""
                        SELECT 1
                        FROM (SELECT pg_advisory_xact_lock(hashtextextended(:lockKey, 0))) AS module_lock
                        """)
                .param("lockKey", "nocode:module:" + moduleName)
                .query(Integer.class)
                .single();
    }

    /** True when a module is registered in metadata and its physical table exists. */
    boolean isRegisteredWithTable(String moduleName) {
        return findModule(moduleName)
                .map(module -> ddlService.tableExists(module.tableName()))
                .orElse(false);
    }

    private Optional<StoredModule> findModule(String moduleName) {
        return jdbcClient.sql(SELECT_MODULE + " WHERE module_key = :moduleKey")
                .param("moduleKey", moduleName)
                .query(this::mapModule)
                .optional();
    }

    private List<StoredField> loadFields(UUID moduleId) {
        return jdbcClient.sql(SELECT_FIELD + " WHERE module_id = :moduleId ORDER BY sort_order, created_at, id")
                .param("moduleId", moduleId)
                .query(this::mapField)
                .list();
    }

    private List<StoredField> loadAllFields() {
        return jdbcClient.sql(SELECT_FIELD + " ORDER BY module_id, sort_order, created_at, id")
                .query(this::mapField)
                .list();
    }

    private void reconcileExisting(
            StoredModule existing,
            List<StoredField> existingFields,
            ValidatedModuleBlueprint desired) {
        if (!existing.tableName().equals(desired.tableName())) {
            throw new ModuleConflictException("Module '" + desired.moduleName() + "' is already bound to table '"
                    + existing.tableName() + "' and cannot be rebound to '" + desired.tableName() + "'.");
        }

        Map<String, StoredField> storedByName = new LinkedHashMap<>();
        for (StoredField field : existingFields) {
            storedByName.put(field.name(), field);
        }
        Map<String, ValidatedField> desiredByName = new LinkedHashMap<>();
        for (ValidatedField field : desired.fields()) {
            desiredByName.put(field.name(), field);
        }

        List<String> removed = storedByName.keySet().stream()
                .filter(name -> !desiredByName.containsKey(name))
                .toList();
        if (!removed.isEmpty()) {
            throw new ModuleConflictException("Fields cannot be removed from an existing module ("
                    + String.join(", ", removed) + "). The schema engine only evolves tables additively; "
                    + "keep the fields or create a new module.");
        }

        for (StoredField stored : storedByName.values()) {
            ValidatedField wanted = desiredByName.get(stored.name());
            List<String> changes = new ArrayList<>();
            if (stored.type() != wanted.type()) {
                changes.add("type '" + stored.type().jsonValue() + "' -> '" + wanted.type().jsonValue() + "'");
            }
            if (stored.required() != wanted.required()) {
                changes.add("required " + stored.required() + " -> " + wanted.required());
            }
            if (stored.unique() != wanted.unique()) {
                changes.add("unique " + stored.unique() + " -> " + wanted.unique());
            }
            if (!Objects.equals(stored.maxLength(), wanted.maxLength())) {
                changes.add("maxLength " + stored.maxLength() + " -> " + wanted.maxLength());
            }
            if (!Objects.equals(stored.relationModule(), wanted.relationModule())) {
                changes.add("relationModule '" + stored.relationModule() + "' -> '" + wanted.relationModule() + "'");
            }
            if (!jsonEquals(stored.defaultValue(), wanted.defaultValue())) {
                changes.add("defaultValue " + stored.defaultValue() + " -> " + wanted.defaultValue());
            }
            if (!changes.isEmpty()) {
                throw new ModuleConflictException("Field '" + stored.name()
                        + "' cannot be modified in place (" + String.join(", ", changes)
                        + "). Only label, options and field order can change for an existing field; "
                        + "add a new field for a different storage definition.");
            }
        }

        Set<String> physicalColumns = ddlService.existingColumns(desired.tableName());
        for (ValidatedField wanted : desired.fields()) {
            if (!storedByName.containsKey(wanted.name()) && physicalColumns.contains(wanted.name())) {
                throw new ModuleConflictException("Column '" + wanted.name() + "' already exists in table '"
                        + desired.tableName() + "' but is not described in metadata. Rename the field or repair the table manually.");
            }
        }
    }

    private void validateNewFieldConstraints(
            List<StoredField> existingFields,
            ValidatedModuleBlueprint desired) {
        Set<String> existingNames = existingFields.stream()
                .map(StoredField::name)
                .collect(Collectors.toSet());
        long rowCount = -1L;

        for (ValidatedField field : desired.fields()) {
            if (existingNames.contains(field.name())) {
                continue;
            }
            boolean requiredWithoutDefault = field.required() && field.defaultValue() == null;
            boolean uniqueWithDefault = field.unique() && field.defaultValue() != null;
            if (!requiredWithoutDefault && !uniqueWithDefault) {
                continue;
            }
            if (rowCount < 0) {
                rowCount = ddlService.rowCount(desired.tableName());
            }
            if (requiredWithoutDefault && rowCount > 0) {
                throw new ModuleConflictException("Field '" + field.name() + "' is required without a defaultValue, "
                        + "but table '" + desired.tableName() + "' already contains " + rowCount
                        + " row(s). Supply a defaultValue or make the field optional.");
            }
            if (uniqueWithDefault && rowCount > 1) {
                throw new ModuleConflictException("Unique field '" + field.name()
                        + "' cannot be added with a non-null defaultValue because table '" + desired.tableName()
                        + "' already contains " + rowCount + " rows that would all receive the same value.");
            }
        }
    }

    private void validateRelationTargets(ValidatedModuleBlueprint desired, Map<String, UUID> targetIds) {
        List<String> errors = new ArrayList<>();
        Map<String, List<StoredField>> storedTargetFields = new HashMap<>();
        for (int i = 0; i < desired.fields().size(); i++) {
            ValidatedField field = desired.fields().get(i);
            if (field.type() != FieldType.RELATION) {
                continue;
            }
            String target = field.relationModule();
            boolean selfTarget = target.equals(desired.moduleName());
            List<StoredField> targetStored = null;
            if (!selfTarget) {
                Optional<StoredModule> targetModule = findModule(target);
                if (targetModule.isEmpty()) {
                    errors.add("fields[" + i + "].relationModule: module '" + target
                            + "' does not exist; create it before referencing it");
                    continue;
                } else if (!ddlService.tableExists(targetModule.get().tableName())) {
                    errors.add("fields[" + i + "].relationModule: table '" + targetModule.get().tableName()
                            + "' for module '" + target + "' is missing");
                    continue;
                } else {
                    targetIds.putIfAbsent(target, targetModule.get().id());
                    targetStored = storedTargetFields.computeIfAbsent(target, key -> loadFields(targetModule.get().id()));
                }
            }

            String displayField = field.relationDisplayField();
            if (displayField == null) {
                continue;
            }
            boolean exists = false;
            boolean textType = false;
            if (selfTarget) {
                for (ValidatedField candidate : desired.fields()) {
                    if (candidate.name().equals(displayField)) {
                        exists = true;
                        textType = candidate.type() == FieldType.STRING || candidate.type() == FieldType.TEXT;
                    }
                }
            } else {
                for (StoredField candidate : targetStored) {
                    if (candidate.name().equals(displayField)) {
                        exists = true;
                        textType = candidate.type() == FieldType.STRING || candidate.type() == FieldType.TEXT;
                    }
                }
            }
            if (!exists) {
                errors.add("fields[" + i + "].relationDisplayField: field '" + displayField
                        + "' does not exist in module '" + target + "'");
            } else if (!textType) {
                errors.add("fields[" + i + "].relationDisplayField: field '" + displayField
                        + "' in module '" + target + "' must be a string or text field");
            }
        }
        if (!errors.isEmpty()) {
            throw new BlueprintValidationException(errors);
        }
    }

    private UUID upsertModule(ValidatedModuleBlueprint desired) {
        return jdbcClient.sql(UPSERT_MODULE_SQL)
                .param("moduleKey", desired.moduleName())
                .param("label", desired.label())
                .param("tableName", desired.tableName())
                .param("softDelete", desired.softDelete())
                .query(UUID.class)
                .single();
    }

    private UUID upsertField(UUID moduleId, ValidatedField field, int sortOrder) {
        String defaultValueJson = field.defaultValue() == null
                ? null
                : writeJson(field.defaultValue());
        String optionsJson = writeJson(field.options());

        ObjectNode validation = objectMapper.getNodeFactory().objectNode();
        if (field.maxLength() != null) {
            validation.put("maxLength", field.maxLength());
        }
        ObjectNode settings = objectMapper.getNodeFactory().objectNode();
        if (field.relationModule() != null) {
            settings.put("relationModule", field.relationModule());
        }
        if (field.relationDisplayField() != null) {
            settings.put("relationDisplayField", field.relationDisplayField());
        }

        return jdbcClient.sql(UPSERT_FIELD_SQL)
                .param("moduleId", moduleId)
                .param("name", field.name())
                .param("label", field.label())
                .param("type", field.type().jsonValue())
                .param("columnName", field.name())
                .param("required", field.required())
                .param("unique", field.unique())
                .param("defaultValue", defaultValueJson, Types.VARCHAR)
                .param("options", optionsJson, Types.VARCHAR)
                .param("validation", writeJson(validation), Types.VARCHAR)
                .param("settings", writeJson(settings), Types.VARCHAR)
                .param("sortOrder", sortOrder)
                .query(UUID.class)
                .single();
    }

    private void upsertRelation(UUID moduleId, UUID fieldId, UUID targetModuleId, ValidatedField field) {
        jdbcClient.sql(UPSERT_RELATION_SQL)
                .param("relationKey", field.name())
                .param("displayName", field.label())
                .param("sourceModuleId", moduleId)
                .param("sourceFieldId", fieldId)
                .param("targetModuleId", targetModuleId)
                .param("relationType", field.unique() ? "one_to_one" : "many_to_one")
                .param("onDeleteAction", field.required() ? "restrict" : "set_null")
                .update();
    }

    private StoredModule mapModule(ResultSet rs, int rowNum) throws SQLException {
        JsonNode settings = readTree(rs.getString("settings_json"));
        JsonNode softDeleteNode = settings == null ? null : settings.get("softDelete");
        boolean softDelete = softDeleteNode != null && softDeleteNode.isBoolean() && softDeleteNode.booleanValue();
        return new StoredModule(
                rs.getObject("id", UUID.class),
                rs.getString("module_key"),
                rs.getString("table_name"),
                rs.getString("display_name"),
                softDelete,
                instant(rs, "created_at"),
                instant(rs, "updated_at"));
    }

    private StoredField mapField(ResultSet rs, int rowNum) throws SQLException {
        String storedType = rs.getString("data_type");
        FieldType type = FieldType.fromJson(storedType)
                .orElseThrow(() -> new IllegalStateException("Unknown stored field type '" + storedType + "'"));

        JsonNode validation = readTree(rs.getString("validation_json"));
        JsonNode maxLengthNode = validation == null ? null : validation.get("maxLength");
        Integer maxLength = maxLengthNode != null && maxLengthNode.isNumber() ? maxLengthNode.asInt() : null;

        JsonNode settings = readTree(rs.getString("settings_json"));
        JsonNode relationNode = settings == null ? null : settings.get("relationModule");
        String relationModule = relationNode != null && relationNode.isString() ? relationNode.stringValue() : null;
        JsonNode relationDisplayNode = settings == null ? null : settings.get("relationDisplayField");
        String relationDisplayField = relationDisplayNode != null && relationDisplayNode.isString()
                ? relationDisplayNode.stringValue()
                : null;

        JsonNode optionsNode = readTree(rs.getString("options_json"));
        ArrayNode options = optionsNode instanceof ArrayNode array
                ? array
                : objectMapper.getNodeFactory().arrayNode();

        return new StoredField(
                rs.getObject("module_id", UUID.class),
                rs.getString("field_key"),
                rs.getString("display_name"),
                type,
                rs.getString("column_name"),
                rs.getBoolean("is_required"),
                rs.getBoolean("is_unique"),
                readTree(rs.getString("default_value_json")),
                maxLength,
                options,
                relationModule,
                relationDisplayField);
    }

    private List<StoredWorkflow> loadAllWorkflows() {
        return jdbcClient.sql(SELECT_WORKFLOW + " ORDER BY module_id")
                .query((rs, rowNum) -> mapWorkflow(rs))
                .list();
    }

    private WorkflowSchema loadWorkflow(UUID moduleId) {
        return jdbcClient.sql(SELECT_WORKFLOW + " AND module_id = :moduleId")
                .param("moduleId", moduleId)
                .query((rs, rowNum) -> mapWorkflow(rs).schema())
                .optional()
                .orElse(null);
    }

    private StoredWorkflow mapWorkflow(ResultSet rs) throws SQLException {
        UUID moduleId = rs.getObject("module_id", UUID.class);
        String initialStatus = rs.getString("initial_status");
        if (initialStatus == null || initialStatus.isBlank()) {
            initialStatus = ModuleBlueprintValidator.DEFAULT_INITIAL_STATUS;
        }
        List<TransitionSchema> transitions = parseTransitions(rs.getString("transitions_json"));
        return new StoredWorkflow(
                moduleId,
                new WorkflowSchema(true, initialStatus, transitions));
    }

    private List<TransitionSchema> parseTransitions(String json) {
        List<TransitionSchema> transitions = new ArrayList<>();
        if (json == null || json.isBlank()) {
            return transitions;
        }
        JsonNode node = objectMapper.readTree(json);
        if (node == null || !node.isArray()) {
            return transitions;
        }
        for (JsonNode item : node) {
            if (!item.isObject()) {
                continue;
            }
            List<String> roles = new ArrayList<>();
            JsonNode rolesNode = item.get("allowedRoles");
            if (rolesNode != null && rolesNode.isArray()) {
                for (JsonNode role : rolesNode) {
                    if (role != null && role.isString()) {
                        roles.add(role.stringValue());
                    }
                }
            }
            transitions.add(new TransitionSchema(
                    text(item, "action"),
                    text(item, "label"),
                    text(item, "from"),
                    text(item, "to"),
                    List.copyOf(roles),
                    booleanValue(item, "requireRemarks"),
                    parseNotifications(item.get("notifications"))));
        }
        return transitions;
    }

    private static TransitionNotificationsSchema parseNotifications(JsonNode node) {
        if (node == null || node.isNull() || !node.isObject()) {
            return null;
        }
        List<String> notifyRoles = new ArrayList<>();
        JsonNode rolesNode = node.get("notifyRoles");
        if (rolesNode != null && rolesNode.isArray()) {
            for (JsonNode role : rolesNode) {
                if (role != null && role.isString()) {
                    notifyRoles.add(role.stringValue());
                }
            }
        }
        String webhookUrl = text(node, "webhookUrl");
        if (notifyRoles.isEmpty() && (webhookUrl == null || webhookUrl.isBlank())) {
            return null;
        }
        return new TransitionNotificationsSchema(List.copyOf(notifyRoles), webhookUrl);
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.get(field);
        return value != null && value.isString() ? value.stringValue() : null;
    }

    private static boolean booleanValue(JsonNode node, String field) {
        JsonNode value = node.get(field);
        return value != null && value.isBoolean() && value.booleanValue();
    }

    private void syncWorkflow(UUID moduleId, ValidatedModuleBlueprint desired) {
        ValidatedWorkflow workflow = desired.workflow();
        if (workflow == null) {
            jdbcClient.sql(DISABLE_WORKFLOW_SQL)
                    .param("moduleId", moduleId)
                    .update();
            return;
        }
        String displayName = desired.label() + " approval workflow";
        if (displayName.length() > ModuleBlueprintValidator.MAX_LABEL_LENGTH) {
            displayName = displayName.substring(0, ModuleBlueprintValidator.MAX_LABEL_LENGTH);
        }
        jdbcClient.sql(UPSERT_WORKFLOW_SQL)
                .param("moduleId", moduleId)
                .param("displayName", displayName)
                .param("description", "Approval state machine for module '" + desired.moduleName() + "'.")
                .param("initialStatus", workflow.initialStatus())
                .param("transitions", workflowTransitionsJson(workflow))
                .update();
    }

    private String workflowTransitionsJson(ValidatedWorkflow workflow) {
        ArrayNode array = objectMapper.getNodeFactory().arrayNode();
        for (ValidatedTransition transition : workflow.transitions()) {
            ObjectNode node = objectMapper.getNodeFactory().objectNode();
            node.put("action", transition.action());
            node.put("label", transition.label());
            node.put("from", transition.from());
            node.put("to", transition.to());
            ArrayNode roles = node.putArray("allowedRoles");
            for (String role : transition.allowedRoles()) {
                roles.add(role);
            }
            node.put("requireRemarks", transition.requireRemarks());
            ValidatedNotifications notifications = transition.notifications();
            if (notifications != null && notifications.hasAny()) {
                ObjectNode notifyNode = node.putObject("notifications");
                ArrayNode notifyRoles = notifyNode.putArray("notifyRoles");
                for (String role : notifications.notifyRoles()) {
                    notifyRoles.add(role);
                }
                if (notifications.webhookUrl() != null) {
                    notifyNode.put("webhookUrl", notifications.webhookUrl());
                } else {
                    notifyNode.putNull("webhookUrl");
                }
            }
            array.add(node);
        }
        return writeJson(array);
    }

    private ModuleSchema toSchema(StoredModule module, List<StoredField> fields, WorkflowSchema workflow) {
        List<FieldSchema> fieldSchemas = fields.stream()
                .map(field -> new FieldSchema(
                        field.name(),
                        field.label(),
                        field.type().jsonValue(),
                        field.required(),
                        field.unique(),
                        field.defaultValue(),
                        field.maxLength(),
                        field.options(),
                        field.relationModule(),
                        field.relationDisplayField(),
                        field.columnName()))
                .toList();
        return new ModuleSchema(
                module.moduleName(),
                module.tableName(),
                module.label(),
                module.softDelete(),
                fieldSchemas,
                workflow,
                module.createdAt(),
                module.updatedAt());
    }

    private JsonNode readTree(String json) {
        if (json == null) {
            return null;
        }
        return objectMapper.readTree(json);
    }

    private String writeJson(JsonNode node) {
        return objectMapper.writeValueAsString(node);
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime value = rs.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }

    /**
     * Structural JSON equality that also treats numerically equal nodes (1, 1.0)
     * as the same value regardless of how PostgreSQL returned them.
     */
    private static boolean jsonEquals(JsonNode left, JsonNode right) {
        if (left == null || right == null) {
            return left == right;
        }
        if (left.isNumber() && right.isNumber()) {
            return left.decimalValue().compareTo(right.decimalValue()) == 0;
        }
        if (left.isObject() && right.isObject()) {
            if (left.size() != right.size()) {
                return false;
            }
            for (var entry : left.properties()) {
                JsonNode other = right.get(entry.getKey());
                if (other == null || !jsonEquals(entry.getValue(), other)) {
                    return false;
                }
            }
            return true;
        }
        if (left.isArray() && right.isArray()) {
            if (left.size() != right.size()) {
                return false;
            }
            for (int i = 0; i < left.size(); i++) {
                if (!jsonEquals(left.get(i), right.get(i))) {
                    return false;
                }
            }
            return true;
        }
        return left.equals(right);
    }

    /** Result of saving a module blueprint. */
    public record SaveResult(ModuleSchema module, boolean created) {}

    private record StoredModule(
            UUID id,
            String moduleName,
            String tableName,
            String label,
            boolean softDelete,
            Instant createdAt,
            Instant updatedAt) {}

    private record StoredField(
            UUID moduleId,
            String name,
            String label,
            FieldType type,
            String columnName,
            boolean required,
            boolean unique,
            JsonNode defaultValue,
            Integer maxLength,
            ArrayNode options,
            String relationModule,
            String relationDisplayField) {}

    private record StoredWorkflow(UUID moduleId, WorkflowSchema schema) {}
}
