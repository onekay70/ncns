package io.nocode.framework.audit;

import io.nocode.framework.data.DataValidationException;
import io.nocode.framework.data.ModuleMetadataCache;
import io.nocode.framework.security.AuthenticatedUser;
import io.nocode.framework.security.ModulePermissionService;
import io.nocode.framework.security.PermissionAction;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Read-only access to the immutable audit trail.
 *
 * <p>Any signed-in user may query the trail for a module they can READ. Querying without a
 * {@code moduleName} filter returns entries across all modules and therefore requires
 * {@code SUPER_ADMIN}. Results are ordered newest first.
 */
@RestController
@RequestMapping(path = "/api/sys/audit-logs", produces = MediaType.APPLICATION_JSON_VALUE)
public class AuditLogController {

    private static final int DEFAULT_LIMIT = 200;

    private static final int MAX_LIMIT = 500;

    private final JdbcClient jdbcClient;

    private final ObjectMapper objectMapper;

    private final ModuleMetadataCache metadataCache;

    private final ModulePermissionService permissionService;

    public AuditLogController(
            JdbcClient jdbcClient,
            ObjectMapper objectMapper,
            ModuleMetadataCache metadataCache,
            ModulePermissionService permissionService) {
        this.jdbcClient = jdbcClient;
        this.objectMapper = objectMapper;
        this.metadataCache = metadataCache;
        this.permissionService = permissionService;
    }

    @GetMapping
    public List<AuditLogEntry> list(
            @RequestParam(name = "moduleName", required = false) String moduleName,
            @RequestParam(name = "recordId", required = false) String recordIdParam,
            @RequestParam(name = "limit", required = false) String limitParam) {
        AuthenticatedUser user = currentUser();
        String normalizedModule = null;
        if (moduleName != null && !moduleName.isBlank()) {
            normalizedModule = moduleName.trim();
            metadataCache.require(normalizedModule);
            permissionService.require(normalizedModule, PermissionAction.READ);
        } else if (!user.superAdmin()) {
            throw new AccessDeniedException(
                    "moduleName is required to view audit history unless you are a SUPER_ADMIN.");
        }

        Long recordId = parseRecordId(recordIdParam);
        int limit = parseLimit(limitParam);

        StringBuilder sql = new StringBuilder("""
                SELECT id, module_name, record_id, action, performed_by,
                       old_data::text AS old_data_json, new_data::text AS new_data_json,
                       ip_address, created_at
                FROM _sys_audit_logs
                """);
        List<String> where = new ArrayList<>();
        Map<String, Object> params = new LinkedHashMap<>();
        if (normalizedModule != null) {
            where.add("module_name = :moduleName");
            params.put("moduleName", normalizedModule);
        }
        if (recordId != null) {
            where.add("record_id = :recordId");
            params.put("recordId", recordId);
        }
        if (!where.isEmpty()) {
            sql.append(" WHERE ").append(String.join(" AND ", where));
        }
        sql.append(" ORDER BY created_at DESC, id DESC LIMIT :limit");
        params.put("limit", limit);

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

    private static Long parseRecordId(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            long parsed = Long.parseLong(raw.trim());
            if (parsed <= 0) {
                throw new DataValidationException("recordId: must be a positive integer");
            }
            return parsed;
        } catch (NumberFormatException ex) {
            throw new DataValidationException("recordId: must be a positive integer");
        }
    }

    private static int parseLimit(String raw) {
        if (raw == null || raw.isBlank()) {
            return DEFAULT_LIMIT;
        }
        try {
            int parsed = Integer.parseInt(raw.trim());
            if (parsed < 1 || parsed > MAX_LIMIT) {
                throw new DataValidationException("limit: must be an integer between 1 and " + MAX_LIMIT);
            }
            return parsed;
        } catch (NumberFormatException ex) {
            throw new DataValidationException("limit: must be an integer between 1 and " + MAX_LIMIT);
        }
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

    /** One audit entry; {@code oldData}/{@code newData} are embedded JSON snapshots. */
    public record AuditLogEntry(
            long id,
            String moduleName,
            long recordId,
            String action,
            String performedBy,
            JsonNode oldData,
            JsonNode newData,
            String ipAddress,
            Instant createdAt) {}
}
