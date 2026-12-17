package io.nocode.framework.dashboard;

import io.nocode.framework.audit.AuditLogController.AuditLogEntry;
import io.nocode.framework.data.ModuleMetadataCache;
import io.nocode.framework.data.ModuleMetadataCache.ModuleDefinition;
import io.nocode.framework.data.ModuleMetadataCache.WorkflowTransition;
import io.nocode.framework.data.SqlIdentifiers;
import io.nocode.framework.security.AuthenticatedUser;
import io.nocode.framework.security.PermissionAction;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Aggregates the dashboard home figures for the signed-in user.
 *
 * <p>Everything is scoped to the modules the user may READ: SUPER_ADMIN sees every enabled
 * module and the full audit trail, while other users only see their accessible modules, their
 * record counts, their pending workflow approvals and audit entries for those modules.
 *
 * <p>Pending approvals are active records whose {@code workflow_status} equals a transition
 * {@code from} state in an accessible workflow-enabled module — i.e. records that some
 * workflow action can currently act on.
 */
@Service
public class DashboardService {

    private static final int RECENT_ACTIVITY_LIMIT = 12;

    private final JdbcClient jdbcClient;

    private final ObjectMapper objectMapper;

    private final ModuleMetadataCache metadataCache;

    public DashboardService(JdbcClient jdbcClient, ObjectMapper objectMapper, ModuleMetadataCache metadataCache) {
        this.jdbcClient = jdbcClient;
        this.objectMapper = objectMapper;
        this.metadataCache = metadataCache;
    }

    @Transactional(readOnly = true)
    public DashboardStats stats() {
        AuthenticatedUser user = currentUser();
        List<String> moduleKeys = jdbcClient.sql(
                        "SELECT module_key FROM _sys_modules WHERE is_enabled ORDER BY module_key")
                .query(String.class)
                .list();

        List<ModuleStats> modules = new ArrayList<>();
        List<PendingSummary> pendingByModule = new ArrayList<>();
        List<String> readableKeys = new ArrayList<>();
        long totalRecords = 0L;
        long pendingApprovals = 0L;

        for (String moduleKey : moduleKeys) {
            ModuleDefinition module = metadataCache.require(moduleKey);
            if (!user.can(module.moduleName(), PermissionAction.READ)) {
                continue;
            }
            readableKeys.add(module.moduleName());
            long recordCount = countActive(module);
            long pending = 0L;
            if (module.workflowEnabled()) {
                List<StatusCount> statusCounts = pendingByStatus(module);
                List<StatusCount> nonZero = new ArrayList<>();
                for (StatusCount statusCount : statusCounts) {
                    pending += statusCount.count();
                    if (statusCount.count() > 0) {
                        nonZero.add(statusCount);
                    }
                }
                if (pending > 0) {
                    pendingByModule.add(new PendingSummary(
                            module.moduleName(), module.label(), pending, List.copyOf(nonZero)));
                }
            }
            totalRecords += recordCount;
            pendingApprovals += pending;
            modules.add(new ModuleStats(
                    module.moduleName(),
                    module.label(),
                    module.tableName(),
                    module.softDelete(),
                    module.workflowEnabled(),
                    recordCount,
                    pending));
        }

        return new DashboardStats(
                Instant.now(),
                user.superAdmin(),
                modules.size(),
                totalRecords,
                pendingApprovals,
                List.copyOf(modules),
                List.copyOf(pendingByModule),
                recentActivity(user, readableKeys));
    }

    private long countActive(ModuleDefinition module) {
        Long count = jdbcClient.sql("SELECT count(*) FROM " + SqlIdentifiers.quoteTable(module.tableName())
                        + " WHERE \"deleted_at\" IS NULL")
                .query(Long.class)
                .single();
        return count == null ? 0L : count;
    }

    private List<StatusCount> pendingByStatus(ModuleDefinition module) {
        Map<String, String> paramByStatus = new LinkedHashMap<>();
        List<String> placeholders = new ArrayList<>();
        for (WorkflowTransition transition : module.workflow().transitions()) {
            String status = transition.from();
            if (!paramByStatus.containsKey(status)) {
                paramByStatus.put(status, "s" + paramByStatus.size());
                placeholders.add(":" + paramByStatus.get(status));
            }
        }
        if (placeholders.isEmpty()) {
            return List.of();
        }
        String sql = "SELECT \"workflow_status\" AS status, count(*) AS total FROM "
                + SqlIdentifiers.quoteTable(module.tableName())
                + " WHERE \"deleted_at\" IS NULL AND \"workflow_status\" IN ("
                + String.join(", ", placeholders) + ")"
                + " GROUP BY \"workflow_status\"";
        JdbcClient.StatementSpec spec = jdbcClient.sql(sql);
        for (Map.Entry<String, String> entry : paramByStatus.entrySet()) {
            spec = spec.param(entry.getValue(), entry.getKey());
        }
        Map<String, Long> counts = new LinkedHashMap<>();
        spec.query((rs, rowNum) -> {
            counts.put(rs.getString("status"), rs.getLong("total"));
            return null;
        }).list();

        List<StatusCount> result = new ArrayList<>();
        for (String status : paramByStatus.keySet()) {
            result.add(new StatusCount(status, counts.getOrDefault(status, 0L)));
        }
        return result;
    }

    private List<AuditLogEntry> recentActivity(AuthenticatedUser user, List<String> readableKeys) {
        StringBuilder sql = new StringBuilder("""
                SELECT id, module_name, record_id, action, performed_by,
                       old_data::text AS old_data_json, new_data::text AS new_data_json,
                       ip_address, created_at
                FROM _sys_audit_logs
                """);
        Map<String, Object> params = new LinkedHashMap<>();
        if (!user.superAdmin()) {
            if (readableKeys.isEmpty()) {
                return List.of();
            }
            List<String> placeholders = new ArrayList<>();
            for (int i = 0; i < readableKeys.size(); i++) {
                placeholders.add(":m" + i);
                params.put("m" + i, readableKeys.get(i));
            }
            sql.append(" WHERE module_name IN (").append(String.join(", ", placeholders)).append(')');
        }
        sql.append(" ORDER BY created_at DESC, id DESC LIMIT :limit");
        params.put("limit", RECENT_ACTIVITY_LIMIT);

        return jdbcClient.sql(sql.toString())
                .params(params)
                .query((rs, rowNum) -> new AuditLogEntry(
                        rs.getLong("id"),
                        rs.getString("module_name"),
                        rs.getLong("record_id"),
                        rs.getString("action"),
                        rs.getString("performed_by"),
                        readJson(rs.getString("old_data_json")),
                        readJson(rs.getString("new_data_json")),
                        rs.getString("ip_address"),
                        instant(rs.getObject("created_at", OffsetDateTime.class))))
                .list();
    }

    private JsonNode readJson(String json) {
        if (json == null || json.isBlank()) {
            return null;
        }
        return objectMapper.readTree(json);
    }

    private static Instant instant(OffsetDateTime value) {
        return value == null ? null : value.toInstant();
    }

    private static AuthenticatedUser currentUser() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null
                || !authentication.isAuthenticated()
                || !(authentication.getPrincipal() instanceof AuthenticatedUser user)) {
            throw new AccessDeniedException("Authentication is required.");
        }
        return user;
    }

    /** Dashboard figures scoped to the signed-in user. */
    public record DashboardStats(
            Instant generatedAt,
            boolean superAdmin,
            int moduleCount,
            long totalRecords,
            long pendingApprovals,
            List<ModuleStats> modules,
            List<PendingSummary> pendingByModule,
            List<AuditLogEntry> recentActivity) {}

    /** Active record and pending-approval counts for one accessible module. */
    public record ModuleStats(
            String moduleName,
            String label,
            String tableName,
            boolean softDelete,
            boolean workflowEnabled,
            long recordCount,
            long pendingApprovals) {}

    /** Pending workflow records for one module, broken down by current status. */
    public record PendingSummary(String moduleName, String label, long total, List<StatusCount> byStatus) {}

    /** Number of pending records currently in one workflow status. */
    public record StatusCount(String status, long count) {}
}
