package io.nocode.framework.security;

import java.nio.charset.StandardCharsets;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Administration of users, roles and the per-role module permission matrix. Every write
 * reloads through {@link AuthService} on the next request, so changes apply immediately to
 * existing JWTs.
 */
@Service
public class AccessAdminService {

    public static final String SUPER_ADMIN_ROLE = "SUPER_ADMIN";

    private static final Pattern USERNAME_PATTERN = Pattern.compile("^[A-Za-z0-9][A-Za-z0-9._-]{0,63}$");

    private static final Pattern ROLE_CODE_PATTERN = Pattern.compile("^[A-Za-z][A-Za-z0-9_]{0,63}$");

    private static final Pattern EMAIL_PATTERN = Pattern.compile("^[^@\\s]+@[^@\\s]+$");

    private static final int MIN_PASSWORD_LENGTH = 8;

    private static final int MAX_PASSWORD_BYTES = 72;

    private final JdbcTemplate jdbcTemplate;

    private final PasswordEncoder passwordEncoder;

    public AccessAdminService(JdbcTemplate jdbcTemplate, PasswordEncoder passwordEncoder) {
        this.jdbcTemplate = jdbcTemplate;
        this.passwordEncoder = passwordEncoder;
    }

    /* ---------------------------------------------------------------------
     * Users
     * ------------------------------------------------------------------- */

    public List<UserView> listUsers() {
        return jdbcTemplate.query("""
                SELECT u.id, u.username, u.full_name, u.email, u.active, u.created_at,
                       COALESCE(array_agg(r.role_code ORDER BY r.role_code)
                                FILTER (WHERE r.role_code IS NOT NULL), '{}') AS roles
                FROM _sys_users u
                LEFT JOIN _sys_user_roles ur ON ur.user_id = u.id
                LEFT JOIN _sys_roles r ON r.id = ur.role_id
                GROUP BY u.id
                ORDER BY u.username
                """, (rs, rowNum) -> mapUser(rs));
    }

    public UserView getUser(UUID id) {
        List<UserView> rows = jdbcTemplate.query("""
                SELECT u.id, u.username, u.full_name, u.email, u.active, u.created_at,
                       COALESCE(array_agg(r.role_code ORDER BY r.role_code)
                                FILTER (WHERE r.role_code IS NOT NULL), '{}') AS roles
                FROM _sys_users u
                LEFT JOIN _sys_user_roles ur ON ur.user_id = u.id
                LEFT JOIN _sys_roles r ON r.id = ur.role_id
                WHERE u.id = ?
                GROUP BY u.id
                """, (rs, rowNum) -> mapUser(rs), id);
        return rows.stream().findFirst()
                .orElseThrow(() -> AccessAdminException.notFound("User " + id + " was not found."));
    }

    @Transactional
    public UserView createUser(CreateUserRequest request) {
        if (request == null) {
            throw AccessAdminException.validation("Request body is required.");
        }
        List<String> errors = new ArrayList<>();
        String username = trimToNull(request.username());
        if (username == null) {
            errors.add("Username is required.");
        } else if (!USERNAME_PATTERN.matcher(username).matches()) {
            errors.add("Username must start with a letter or digit and contain only letters, digits, dots, underscores or hyphens (max 64 characters).");
        }
        validatePassword(request.password(), errors);
        String fullName = validateFullName(request.fullName(), errors);
        String email = validateEmail(request.email(), errors);
        List<String> roles = validateRoles(request.roles() == null ? List.of() : request.roles(), errors);
        if (!errors.isEmpty()) {
            throw AccessAdminException.validation(errors);
        }

        Boolean exists = jdbcTemplate.queryForObject(
                "SELECT EXISTS (SELECT 1 FROM _sys_users WHERE username = ?)", Boolean.class, username);
        if (Boolean.TRUE.equals(exists)) {
            throw AccessAdminException.conflict("Username '" + username + "' already exists.");
        }

        UUID id = jdbcTemplate.queryForObject("""
                INSERT INTO _sys_users (username, password_hash, full_name, email, active)
                VALUES (?, ?, ?, ?, ?)
                RETURNING id
                """, UUID.class, username, passwordEncoder.encode(request.password()), fullName, email,
                request.active() == null || request.active());

        replaceUserRoles(id, roles);
        return getUser(id);
    }

    @Transactional
    public UserView updateUser(UUID id, UpdateUserRequest request, UUID callerId) {
        if (request == null) {
            throw AccessAdminException.validation("Request body is required.");
        }
        UserView target = getUser(id);
        List<String> errors = new ArrayList<>();
        String fullName = request.fullName() == null
                ? target.fullName()
                : validateFullName(request.fullName(), errors);
        String email = request.email() == null
                ? target.email()
                : validateEmail(request.email(), errors);
        List<String> roles = request.roles() == null
                ? target.roles()
                : validateRoles(request.roles(), errors);
        boolean newActive = request.active() == null ? target.active() : request.active();
        if (!errors.isEmpty()) {
            throw AccessAdminException.validation(errors);
        }

        boolean self = id.equals(callerId);
        if (self && !newActive) {
            throw AccessAdminException.conflict("You cannot deactivate your own account.");
        }
        if (self && !roles.contains(SUPER_ADMIN_ROLE)) {
            throw AccessAdminException.conflict("You cannot remove the SUPER_ADMIN role from your own account.");
        }
        boolean wasActiveSuper = target.active() && target.roles().contains(SUPER_ADMIN_ROLE);
        boolean staysActiveSuper = newActive && roles.contains(SUPER_ADMIN_ROLE);
        if (wasActiveSuper && !staysActiveSuper && !hasOtherActiveSuperAdmin(id)) {
            throw AccessAdminException.conflict("At least one active SUPER_ADMIN account is required.");
        }

        jdbcTemplate.update("""
                UPDATE _sys_users SET full_name = ?, email = ?, active = ? WHERE id = ?
                """, fullName, email, newActive, id);
        if (request.roles() != null) {
            replaceUserRoles(id, roles);
        }
        return getUser(id);
    }

    @Transactional
    public UserView setUserActive(UUID id, Boolean active, UUID callerId) {
        if (active == null) {
            throw AccessAdminException.validation("Field 'active' is required (true or false).");
        }
        UserView target = getUser(id);
        if (id.equals(callerId) && !active) {
            throw AccessAdminException.conflict("You cannot deactivate your own account.");
        }
        if (target.active() && !active && target.roles().contains(SUPER_ADMIN_ROLE)
                && !hasOtherActiveSuperAdmin(id)) {
            throw AccessAdminException.conflict("At least one active SUPER_ADMIN account is required.");
        }
        jdbcTemplate.update("UPDATE _sys_users SET active = ? WHERE id = ?", active, id);
        return getUser(id);
    }

    @Transactional
    public void resetPassword(UUID id, ResetPasswordRequest request) {
        getUser(id);
        if (request == null) {
            throw AccessAdminException.validation("Request body is required.");
        }
        List<String> errors = new ArrayList<>();
        validatePassword(request.password(), errors);
        if (!errors.isEmpty()) {
            throw AccessAdminException.validation(errors);
        }
        jdbcTemplate.update(
                "UPDATE _sys_users SET password_hash = ? WHERE id = ?",
                passwordEncoder.encode(request.password()), id);
    }

    @Transactional
    public void deleteUser(UUID id, UUID callerId) {
        UserView target = getUser(id);
        if (id.equals(callerId)) {
            throw AccessAdminException.conflict("You cannot delete your own account.");
        }
        if (target.active() && target.roles().contains(SUPER_ADMIN_ROLE)
                && !hasOtherActiveSuperAdmin(id)) {
            throw AccessAdminException.conflict("At least one active SUPER_ADMIN account is required.");
        }
        jdbcTemplate.update("DELETE FROM _sys_users WHERE id = ?", id);
    }

    /* ---------------------------------------------------------------------
     * Roles
     * ------------------------------------------------------------------- */

    public List<RoleView> listRoles() {
        return jdbcTemplate.query("""
                SELECT r.id, r.role_code, r.role_name, r.created_at,
                       (SELECT count(*) FROM _sys_user_roles ur WHERE ur.role_id = r.id) AS user_count
                FROM _sys_roles r
                ORDER BY r.role_code
                """, (rs, rowNum) -> mapRole(rs));
    }

    public RoleView getRole(String roleCode) {
        List<RoleView> rows = jdbcTemplate.query("""
                SELECT r.id, r.role_code, r.role_name, r.created_at,
                       (SELECT count(*) FROM _sys_user_roles ur WHERE ur.role_id = r.id) AS user_count
                FROM _sys_roles r
                WHERE r.role_code = ?
                """, (rs, rowNum) -> mapRole(rs), roleCode);
        return rows.stream().findFirst()
                .orElseThrow(() -> AccessAdminException.notFound("Role '" + roleCode + "' was not found."));
    }

    @Transactional
    public RoleView createRole(RoleRequest request) {
        if (request == null) {
            throw AccessAdminException.validation("Request body is required.");
        }
        List<String> errors = new ArrayList<>();
        String roleCode = trimToNull(request.roleCode());
        if (roleCode == null) {
            errors.add("Role code is required.");
        } else if (!ROLE_CODE_PATTERN.matcher(roleCode).matches()) {
            errors.add("Role code must start with a letter and contain only letters, digits or underscores (max 64 characters).");
        }
        String roleName = validateRoleName(request.roleName(), errors);
        if (!errors.isEmpty()) {
            throw AccessAdminException.validation(errors);
        }
        Boolean exists = jdbcTemplate.queryForObject(
                "SELECT EXISTS (SELECT 1 FROM _sys_roles WHERE role_code = ?)", Boolean.class, roleCode);
        if (Boolean.TRUE.equals(exists)) {
            throw AccessAdminException.conflict("Role '" + roleCode + "' already exists.");
        }
        jdbcTemplate.update("INSERT INTO _sys_roles (role_code, role_name) VALUES (?, ?)", roleCode, roleName);
        return getRole(roleCode);
    }

    @Transactional
    public RoleView updateRole(String roleCode, RoleRequest request) {
        RoleView current = getRole(roleCode);
        if (request == null) {
            throw AccessAdminException.validation("Request body is required.");
        }
        List<String> errors = new ArrayList<>();
        if (request.roleCode() != null && !request.roleCode().trim().equals(current.roleCode())) {
            errors.add("Role code cannot be changed; create a new role instead.");
        }
        String roleName = validateRoleName(request.roleName(), errors);
        if (!errors.isEmpty()) {
            throw AccessAdminException.validation(errors);
        }
        jdbcTemplate.update("UPDATE _sys_roles SET role_name = ? WHERE role_code = ?", roleName, current.roleCode());
        return getRole(current.roleCode());
    }

    @Transactional
    public void deleteRole(String roleCode) {
        RoleView role = getRole(roleCode);
        if (SUPER_ADMIN_ROLE.equals(role.roleCode())) {
            throw AccessAdminException.conflict("The built-in SUPER_ADMIN role cannot be deleted.");
        }
        if (role.userCount() > 0) {
            throw AccessAdminException.conflict("Role '" + role.roleCode() + "' is still assigned to "
                    + role.userCount() + " user(s). Remove it from those users first.");
        }
        jdbcTemplate.update("DELETE FROM _sys_roles WHERE role_code = ?", role.roleCode());
    }

    /* ---------------------------------------------------------------------
     * Permission matrix
     * ------------------------------------------------------------------- */

    public PermissionMatrixView permissionMatrix() {
        List<RoleView> roles = listRoles();
        List<ModuleSummary> modules = jdbcTemplate.query("""
                SELECT module_key, display_name FROM _sys_modules
                ORDER BY display_name, module_key
                """, (rs, rowNum) -> new ModuleSummary(rs.getString("module_key"), rs.getString("display_name")));

        // Return a complete roles x modules grid: modules without a stored row default to
        // all-false so clients can render checkboxes without null checks.
        Map<String, Map<String, ModulePermission>> grants = new LinkedHashMap<>();
        for (RoleView role : roles) {
            Map<String, ModulePermission> row = new LinkedHashMap<>();
            for (ModuleSummary module : modules) {
                row.put(module.moduleName(), ModulePermission.NONE);
            }
            grants.put(role.roleCode(), row);
        }
        List<GrantRow> rows = jdbcTemplate.query("""
                SELECT role_code, module_name, can_create, can_read, can_update, can_delete
                FROM _sys_module_permissions
                ORDER BY role_code, module_name
                """, (rs, rowNum) -> new GrantRow(
                rs.getString("role_code"),
                rs.getString("module_name"),
                new ModulePermission(
                        rs.getBoolean("can_create"),
                        rs.getBoolean("can_read"),
                        rs.getBoolean("can_update"),
                        rs.getBoolean("can_delete"))));
        for (GrantRow row : rows) {
            grants.computeIfAbsent(row.roleCode(), key -> new LinkedHashMap<>())
                    .put(row.moduleName(), row.permission());
        }
        return new PermissionMatrixView(roles, modules, grants);
    }

    @Transactional
    public RolePermissionsView updateRolePermissions(String roleCode, PermissionUpdateRequest request) {
        RoleView role = getRole(roleCode);
        if (SUPER_ADMIN_ROLE.equals(role.roleCode())) {
            throw AccessAdminException.conflict(
                    "SUPER_ADMIN bypasses module permissions, so its matrix cannot be edited.");
        }
        if (request == null || request.grants() == null) {
            throw AccessAdminException.validation(
                    "Request body must contain a 'grants' object keyed by module name.");
        }
        Set<String> knownModules = new HashSet<>(jdbcTemplate.queryForList(
                "SELECT module_key FROM _sys_modules", String.class));
        List<String> errors = new ArrayList<>();
        Map<String, ModulePermission> cleaned = new LinkedHashMap<>();
        for (Map.Entry<String, ModuleGrant> entry : request.grants().entrySet()) {
            String moduleName = entry.getKey() == null ? "" : entry.getKey().trim();
            if (!knownModules.contains(moduleName)) {
                errors.add("Unknown module '" + moduleName + "'.");
                continue;
            }
            ModuleGrant grant = entry.getValue();
            ModulePermission permission = grant == null ? ModulePermission.NONE : new ModulePermission(
                    Boolean.TRUE.equals(grant.canCreate()),
                    Boolean.TRUE.equals(grant.canRead()),
                    Boolean.TRUE.equals(grant.canUpdate()),
                    Boolean.TRUE.equals(grant.canDelete()));
            cleaned.put(moduleName, permission);
        }
        if (!errors.isEmpty()) {
            throw AccessAdminException.validation(errors);
        }

        jdbcTemplate.update("DELETE FROM _sys_module_permissions WHERE role_code = ?", role.roleCode());
        Map<String, ModulePermission> saved = new LinkedHashMap<>();
        for (Map.Entry<String, ModulePermission> entry : cleaned.entrySet()) {
            ModulePermission permission = entry.getValue();
            if (!permission.canCreate() && !permission.canRead()
                    && !permission.canUpdate() && !permission.canDelete()) {
                continue;
            }
            jdbcTemplate.update("""
                    INSERT INTO _sys_module_permissions
                        (role_code, module_name, can_create, can_read, can_update, can_delete)
                    VALUES (?, ?, ?, ?, ?, ?)
                    """, role.roleCode(), entry.getKey(), permission.canCreate(), permission.canRead(),
                    permission.canUpdate(), permission.canDelete());
            saved.put(entry.getKey(), permission);
        }
        return new RolePermissionsView(role.roleCode(), saved);
    }

    /* ---------------------------------------------------------------------
     * Helpers
     * ------------------------------------------------------------------- */

    private void replaceUserRoles(UUID userId, List<String> roleCodes) {
        jdbcTemplate.update("DELETE FROM _sys_user_roles WHERE user_id = ?", userId);
        for (String roleCode : roleCodes) {
            jdbcTemplate.update("""
                    INSERT INTO _sys_user_roles (user_id, role_id)
                    SELECT ?, id FROM _sys_roles WHERE role_code = ?
                    ON CONFLICT DO NOTHING
                    """, userId, roleCode);
        }
    }

    private List<String> validateRoles(List<String> roles, List<String> errors) {
        LinkedHashSet<String> cleaned = new LinkedHashSet<>();
        for (String raw : roles) {
            if (raw == null) {
                continue;
            }
            String code = raw.trim();
            if (!code.isEmpty()) {
                cleaned.add(code);
            }
        }
        if (cleaned.isEmpty()) {
            return List.of();
        }
        Set<String> known = new HashSet<>(jdbcTemplate.queryForList("SELECT role_code FROM _sys_roles", String.class));
        List<String> unknown = new ArrayList<>();
        for (String code : cleaned) {
            if (!known.contains(code)) {
                unknown.add(code);
            }
        }
        if (!unknown.isEmpty()) {
            for (String code : unknown) {
                errors.add("Unknown role '" + code + "'.");
            }
            return List.of();
        }
        return List.copyOf(new TreeSet<>(cleaned));
    }

    private static void validatePassword(String password, List<String> errors) {
        if (password == null || password.isEmpty()) {
            errors.add("Password is required.");
            return;
        }
        if (password.length() < MIN_PASSWORD_LENGTH) {
            errors.add("Password must be at least " + MIN_PASSWORD_LENGTH + " characters.");
        }
        if (password.getBytes(StandardCharsets.UTF_8).length > MAX_PASSWORD_BYTES) {
            errors.add("Password must be at most " + MAX_PASSWORD_BYTES + " bytes.");
        }
    }

    private static String validateFullName(String raw, List<String> errors) {
        String fullName = trimToNull(raw);
        if (fullName != null && fullName.length() > 160) {
            errors.add("Full name must be at most 160 characters.");
        }
        return fullName;
    }

    private static String validateEmail(String raw, List<String> errors) {
        String email = trimToNull(raw);
        if (email == null) {
            return null;
        }
        if (email.length() > 255) {
            errors.add("Email must be at most 255 characters.");
        } else if (!EMAIL_PATTERN.matcher(email).matches()) {
            errors.add("Email must be a valid email address.");
        }
        return email;
    }

    private static String validateRoleName(String raw, List<String> errors) {
        String roleName = trimToNull(raw);
        if (roleName == null) {
            errors.add("Role name is required.");
        } else if (roleName.length() > 160) {
            errors.add("Role name must be at most 160 characters.");
        }
        return roleName;
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    /** True when another active account (besides {@code userId}) still holds SUPER_ADMIN. */
    private boolean hasOtherActiveSuperAdmin(UUID userId) {
        Long count = jdbcTemplate.queryForObject("""
                SELECT count(DISTINCT u.id)
                FROM _sys_users u
                JOIN _sys_user_roles ur ON ur.user_id = u.id
                JOIN _sys_roles r ON r.id = ur.role_id
                WHERE r.role_code = ? AND u.active = true AND u.id <> ?
                """, Long.class, SUPER_ADMIN_ROLE, userId);
        return count != null && count > 0;
    }

    private static UserView mapUser(ResultSet rs) throws SQLException {
        List<String> roles = new ArrayList<>();
        java.sql.Array roleArray = rs.getArray("roles");
        if (roleArray != null) {
            Object raw = roleArray.getArray();
            if (raw instanceof Object[] values) {
                for (Object value : values) {
                    if (value != null) {
                        roles.add(value.toString());
                    }
                }
            }
        }
        return new UserView(
                rs.getObject("id", UUID.class),
                rs.getString("username"),
                rs.getString("full_name"),
                rs.getString("email"),
                rs.getBoolean("active"),
                List.copyOf(roles),
                rs.getTimestamp("created_at").toInstant());
    }

    private static RoleView mapRole(ResultSet rs) throws SQLException {
        return new RoleView(
                rs.getObject("id", UUID.class),
                rs.getString("role_code"),
                rs.getString("role_name"),
                rs.getLong("user_count"),
                rs.getTimestamp("created_at").toInstant());
    }

    /* ---------------------------------------------------------------------
     * Request / response records
     * ------------------------------------------------------------------- */

    public record UserView(
            UUID id,
            String username,
            String fullName,
            String email,
            boolean active,
            List<String> roles,
            Instant createdAt) {}

    public record RoleView(
            UUID id,
            String roleCode,
            String roleName,
            long userCount,
            Instant createdAt) {}

    public record ModuleSummary(String moduleName, String label) {}

    public record PermissionMatrixView(
            List<RoleView> roles,
            List<ModuleSummary> modules,
            Map<String, Map<String, ModulePermission>> grants) {}

    public record RolePermissionsView(String roleCode, Map<String, ModulePermission> grants) {}

    public record CreateUserRequest(
            String username,
            String password,
            String fullName,
            String email,
            Boolean active,
            List<String> roles) {}

    public record UpdateUserRequest(
            String fullName,
            String email,
            Boolean active,
            List<String> roles) {}

    public record ResetPasswordRequest(String password) {}

    public record StatusRequest(Boolean active) {}

    public record RoleRequest(String roleCode, String roleName) {}

    public record ModuleGrant(
            Boolean canCreate,
            Boolean canRead,
            Boolean canUpdate,
            Boolean canDelete) {}

    public record PermissionUpdateRequest(Map<String, ModuleGrant> grants) {}

    private record GrantRow(String roleCode, String moduleName, ModulePermission permission) {}
}
