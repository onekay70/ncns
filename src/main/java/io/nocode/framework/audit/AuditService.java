package io.nocode.framework.audit;

import io.nocode.framework.security.AuthenticatedUser;
import jakarta.servlet.http.HttpServletRequest;
import java.sql.Types;
import java.util.Map;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

/**
 * Appends immutable audit entries to {@code _sys_audit_logs} for record changes, workflow
 * transitions and workflow notification deliveries. Inserts for data changes run inside the
 * caller's transaction, so the audit row commits or rolls back together with the data change it
 * describes; {@link #recordIndependent} opens its own transaction for after-commit work.
 *
 * <p>The table is protected by a BEFORE UPDATE OR DELETE trigger; this service only inserts.
 */
@Service
public class AuditService {

    public static final String ACTION_CREATE = "CREATE";

    public static final String ACTION_UPDATE = "UPDATE";

    public static final String ACTION_DELETE = "DELETE";

    public static final String ACTION_WORKFLOW_TRANSITION = "WORKFLOW_TRANSITION";

    public static final String ACTION_NOTIFICATION = "NOTIFICATION";

    private static final int MAX_ACTOR_LENGTH = 64;

    private static final int MAX_IP_LENGTH = 64;

    private static final String INSERT_SQL = """
            INSERT INTO _sys_audit_logs
                (module_name, record_id, action, performed_by, old_data, new_data, ip_address)
            VALUES
                (:moduleName, :recordId, :action, :performedBy,
                 CAST(:oldData AS jsonb), CAST(:newData AS jsonb), :ipAddress)
            """;

    private final JdbcClient jdbcClient;

    private final ObjectMapper objectMapper;

    public AuditService(JdbcClient jdbcClient, ObjectMapper objectMapper) {
        this.jdbcClient = jdbcClient;
        this.objectMapper = objectMapper;
    }

    /**
     * Records one audit entry.
     *
     * @param oldRow row snapshot before the change; {@code null} for CREATE
     * @param newRow row snapshot after the change; {@code null} for hard DELETE
     */
    public void record(
            String moduleName,
            long recordId,
            String action,
            Map<String, Object> oldRow,
            Map<String, Object> newRow,
            HttpServletRequest request) {
        insert(
                moduleName,
                recordId,
                action,
                currentUsername(),
                oldRow,
                newRow,
                clientIp(request));
    }

    /**
     * Records one audit entry in an independent transaction, used for after-commit delivery
     * status rows that must survive even though the originating transaction has finished.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void recordIndependent(
            String moduleName,
            long recordId,
            String action,
            String performedBy,
            String ipAddress,
            Map<String, Object> oldRow,
            Map<String, Object> newRow) {
        String actor = performedBy == null || performedBy.isBlank()
                ? "system"
                : truncate(performedBy.trim(), MAX_ACTOR_LENGTH);
        String ip = ipAddress == null || ipAddress.isBlank()
                ? null
                : truncate(ipAddress.replace("\0", "").trim(), MAX_IP_LENGTH);
        insert(moduleName, recordId, action, actor, oldRow, newRow, ip == null || ip.isEmpty() ? null : ip);
    }

    /** Captures the signed-in actor and client IP for later after-commit auditing. */
    public Actor currentActor(HttpServletRequest request) {
        return new Actor(currentUsername(), clientIp(request));
    }

    private void insert(
            String moduleName,
            long recordId,
            String action,
            String performedBy,
            Map<String, Object> oldRow,
            Map<String, Object> newRow,
            String ipAddress) {
        String oldJson = oldRow == null ? null : objectMapper.writeValueAsString(oldRow);
        String newJson = newRow == null ? null : objectMapper.writeValueAsString(newRow);
        jdbcClient.sql(INSERT_SQL)
                .param("moduleName", moduleName)
                .param("recordId", recordId)
                .param("action", action)
                .param("performedBy", performedBy)
                .param("oldData", oldJson, Types.VARCHAR)
                .param("newData", newJson, Types.VARCHAR)
                .param("ipAddress", ipAddress, Types.VARCHAR)
                .update();
    }

    private static String currentUsername() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication != null
                && authentication.getPrincipal() instanceof AuthenticatedUser user
                && user.username() != null
                && !user.username().isBlank()) {
            return truncate(user.username().trim(), MAX_ACTOR_LENGTH);
        }
        return "system";
    }

    private static String clientIp(HttpServletRequest request) {
        if (request == null) {
            return null;
        }
        String forwarded = request.getHeader("X-Forwarded-For");
        String candidate = null;
        if (forwarded != null && !forwarded.isBlank()) {
            int comma = forwarded.indexOf(',');
            candidate = (comma >= 0 ? forwarded.substring(0, comma) : forwarded).trim();
        }
        if (candidate == null || candidate.isBlank()) {
            candidate = request.getRemoteAddr();
        }
        if (candidate == null) {
            return null;
        }
        candidate = candidate.replace("\0", "").trim();
        if (candidate.isEmpty()) {
            return null;
        }
        return truncate(candidate, MAX_IP_LENGTH);
    }

    private static String truncate(String value, int maxLength) {
        return value.length() <= maxLength ? value : value.substring(0, maxLength);
    }

    /** Actor snapshot (username + client IP) for after-commit audit entries. */
    public record Actor(String username, String ipAddress) {}
}
