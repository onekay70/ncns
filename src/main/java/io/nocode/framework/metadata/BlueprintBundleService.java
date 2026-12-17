package io.nocode.framework.metadata;

import io.nocode.framework.metadata.BlueprintBundle.ImportResult;
import io.nocode.framework.metadata.BlueprintBundle.ImportResult.ImportedModule;
import io.nocode.framework.metadata.ModuleBlueprint.FieldBlueprint;
import io.nocode.framework.metadata.ModuleBlueprint.TransitionBlueprint;
import io.nocode.framework.metadata.ModuleBlueprint.TransitionNotifications;
import io.nocode.framework.metadata.ModuleBlueprint.WorkflowBlueprint;
import io.nocode.framework.metadata.ModuleBlueprintValidator.ValidatedField;
import io.nocode.framework.metadata.ModuleBlueprintValidator.ValidatedModuleBlueprint;
import io.nocode.framework.metadata.ModuleSchema.TransitionNotificationsSchema;
import io.nocode.framework.metadata.ModuleSchema.TransitionSchema;
import io.nocode.framework.metadata.ModuleSchema.WorkflowSchema;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;

/**
 * Exports and imports whole blueprint bundles.
 *
 * <p>Every module in an imported bundle is applied through {@link MetadataService#saveModule}
 * inside one transaction, so validation, additive-only reconciliation, relation checks,
 * {@code DynamicDdlService} table synchronisation, metadata upserts and cache eviction are
 * the same as deploying a single module in App Studio. If any module fails, the whole
 * bundle is rolled back, including the DDL of modules that were already processed.
 */
@Service
public class BlueprintBundleService {

    private static final Logger log = LoggerFactory.getLogger(BlueprintBundleService.class);

    private final MetadataService metadataService;

    public BlueprintBundleService(MetadataService metadataService) {
        this.metadataService = metadataService;
    }

    /** Returns every registered module as a re-importable bundle. */
    @Transactional(readOnly = true)
    public BlueprintBundle exportBundle() {
        List<ModuleBlueprint> modules = metadataService.listModules().stream()
                .map(BlueprintBundleService::toBlueprint)
                .toList();
        return BlueprintBundle.of(Instant.now(), modules);
    }

    /**
     * Validates a bundle, orders modules so relation targets exist before they are referenced,
     * then creates or updates every module in one transaction.
     */
    @Transactional
    public ImportResult importBundle(BlueprintBundle bundle) {
        if (bundle == null) {
            throw new BlueprintValidationException(List.of("request body is required"));
        }
        List<String> errors = new ArrayList<>();
        if (bundle.format() != null && !BlueprintBundle.FORMAT.equals(bundle.format())) {
            errors.add("format: must be '" + BlueprintBundle.FORMAT + "' but was '" + bundle.format() + "'");
        }
        if (bundle.version() != null && bundle.version() != BlueprintBundle.CURRENT_VERSION) {
            errors.add("version: unsupported bundle version " + bundle.version()
                    + " (this server supports version " + BlueprintBundle.CURRENT_VERSION + ")");
        }
        List<ModuleBlueprint> rawModules = bundle.modules();
        if (rawModules == null) {
            errors.add("modules is required and must be a JSON array");
            throw new BlueprintValidationException(errors);
        }
        if (rawModules.isEmpty()) {
            if (!errors.isEmpty()) {
                throw new BlueprintValidationException(errors);
            }
            return new ImportResult(0, 0, 0, List.of());
        }

        // Validate every module before touching the database so all errors are reported at once.
        List<PendingModule> pending = new ArrayList<>();
        Set<String> seenNames = new HashSet<>();
        for (int i = 0; i < rawModules.size(); i++) {
            String prefix = "modules[" + i + "]";
            ModuleBlueprint raw = rawModules.get(i);
            if (raw == null) {
                errors.add(prefix + " must not be null");
                continue;
            }
            String moduleName = raw.moduleName();
            if (moduleName != null && !moduleName.isBlank() && !seenNames.add(moduleName)) {
                errors.add(prefix + " (" + moduleName + "): duplicate moduleName in bundle");
                continue;
            }
            try {
                ValidatedModuleBlueprint validated = ModuleBlueprintValidator.validate(raw);
                pending.add(new PendingModule(i, raw, validated));
            } catch (BlueprintValidationException ex) {
                String label = moduleName == null || moduleName.isBlank() ? "?" : moduleName;
                for (String error : ex.errors()) {
                    errors.add(prefix + " (" + label + "): " + error);
                }
            }
        }
        if (!errors.isEmpty()) {
            throw new BlueprintValidationException(errors);
        }

        List<PendingModule> ordered = orderByDependencies(pending);

        int created = 0;
        int updated = 0;
        List<ImportedModule> results = new ArrayList<>(ordered.size());
        for (PendingModule module : ordered) {
            MetadataService.SaveResult saved = metadataService.saveModule(module.blueprint());
            if (saved.created()) {
                created++;
            } else {
                updated++;
            }
            results.add(new ImportedModule(
                    saved.module().moduleName(),
                    saved.created() ? "created" : "updated",
                    saved.module().tableName(),
                    saved.module().fields().size()));
        }

        log.info("Blueprint bundle imported: {} module(s) ({} created, {} updated)",
                results.size(), created, updated);
        return new ImportResult(results.size(), created, updated, results);
    }

    /**
     * Orders bundled modules so that every relation target that is not already registered
     * is applied first. Self-relations are ignored. Cycles between modules that do not yet
     * exist (or targets missing from both the bundle and metadata) are reported as
     * validation errors instead of partially applying the bundle.
     */
    private List<PendingModule> orderByDependencies(List<PendingModule> pending) {
        List<PendingModule> remaining = new ArrayList<>(pending);
        List<PendingModule> ordered = new ArrayList<>(pending.size());
        Set<String> scheduled = new HashSet<>();
        Map<String, Boolean> registered = new HashMap<>();

        while (!remaining.isEmpty()) {
            PendingModule ready = null;
            for (PendingModule candidate : remaining) {
                if (dependenciesSatisfied(candidate.validated(), scheduled, registered)) {
                    ready = candidate;
                    break;
                }
            }
            if (ready == null) {
                List<String> errors = new ArrayList<>();
                for (PendingModule stuck : remaining) {
                    String name = stuck.validated().moduleName();
                    for (ValidatedField field : stuck.validated().fields()) {
                        if (field.type() != FieldType.RELATION) {
                            continue;
                        }
                        String target = field.relationModule();
                        if (target == null || target.equals(name) || scheduled.contains(target)) {
                            continue;
                        }
                        if (!isRegistered(target, registered)) {
                            errors.add("modules[" + stuck.index() + "] (" + name + "): field '" + field.name()
                                    + "' targets module '" + target + "', which is not registered (or existing) and is "
                                    + "not applied before it in this bundle — add the target module to the bundle or "
                                    + "resolve the dependency cycle between bundled modules");
                        }
                    }
                }
                if (errors.isEmpty()) {
                    errors.add("modules: relation dependencies between bundled modules form a cycle that cannot be created");
                }
                throw new BlueprintValidationException(errors);
            }
            remaining.remove(ready);
            ordered.add(ready);
            scheduled.add(ready.validated().moduleName());
        }
        return ordered;
    }

    private boolean dependenciesSatisfied(
            ValidatedModuleBlueprint validated,
            Set<String> scheduled,
            Map<String, Boolean> registered) {
        for (ValidatedField field : validated.fields()) {
            if (field.type() != FieldType.RELATION) {
                continue;
            }
            String target = field.relationModule();
            if (target == null || target.equals(validated.moduleName())) {
                continue;
            }
            if (!scheduled.contains(target) && !isRegistered(target, registered)) {
                return false;
            }
        }
        return true;
    }

    private boolean isRegistered(String moduleName, Map<String, Boolean> cache) {
        return cache.computeIfAbsent(moduleName, metadataService::isRegisteredWithTable);
    }

    /** Converts stored metadata into the portable blueprint shape (no physical names or timestamps). */
    static ModuleBlueprint toBlueprint(ModuleSchema module) {
        List<FieldBlueprint> fields = module.fields().stream()
                .map(field -> {
                    String type = field.type();
                    boolean textType = "string".equals(type) || "text".equals(type);
                    JsonNode options = field.options() != null && !field.options().isEmpty()
                            ? field.options()
                            : null;
                    JsonNode defaultValue = field.defaultValue() != null && !field.defaultValue().isNull()
                            ? field.defaultValue()
                            : null;
                    return new FieldBlueprint(
                            field.name(),
                            field.label(),
                            type,
                            field.required(),
                            field.unique(),
                            defaultValue,
                            textType ? field.maxLength() : null,
                            options,
                            field.relationModule(),
                            field.relationDisplayField());
                })
                .toList();

        WorkflowBlueprint workflow = null;
        WorkflowSchema storedWorkflow = module.workflow();
        if (storedWorkflow != null && storedWorkflow.enabled()) {
            List<TransitionBlueprint> transitions = storedWorkflow.transitions().stream()
                    .map(BlueprintBundleService::toTransitionBlueprint)
                    .toList();
            workflow = new WorkflowBlueprint(true, storedWorkflow.initialStatus(), transitions);
        }

        return new ModuleBlueprint(
                module.moduleName(),
                module.label(),
                module.softDelete(),
                fields,
                workflow);
    }

    private static TransitionBlueprint toTransitionBlueprint(TransitionSchema transition) {
        TransitionNotificationsSchema notifications = transition.notifications();
        TransitionNotifications notificationBlueprint = notifications == null
                ? null
                : new TransitionNotifications(notifications.notifyRoles(), notifications.webhookUrl());
        return new TransitionBlueprint(
                transition.action(),
                transition.label(),
                transition.from(),
                transition.to(),
                transition.allowedRoles(),
                transition.requireRemarks(),
                notificationBlueprint);
    }

    private record PendingModule(int index, ModuleBlueprint blueprint, ValidatedModuleBlueprint validated) {}
}
