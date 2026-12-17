package io.nocode.framework.security;

import io.nocode.framework.security.JwtService.Token;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

/**
 * Loads users, roles and merged module permissions from PostgreSQL and authenticates
 * username/password login requests.
 */
@Service
public class AuthService {

    private final JdbcTemplate jdbcTemplate;

    private final PasswordEncoder passwordEncoder;

    private final JwtService jwtService;

    public AuthService(JdbcTemplate jdbcTemplate, PasswordEncoder passwordEncoder, JwtService jwtService) {
        this.jdbcTemplate = jdbcTemplate;
        this.passwordEncoder = passwordEncoder;
        this.jwtService = jwtService;
    }

    public LoginResponse login(String username, String password) {
        if (username == null || username.isBlank() || password == null || password.isEmpty()) {
            throw new InvalidCredentialsException();
        }
        Optional<AccountRow> account = findAccount(username.trim());
        if (account.isEmpty()) {
            throw new InvalidCredentialsException();
        }
        AccountRow row = account.get();
        if (!row.active() || !passwordEncoder.matches(password, row.passwordHash())) {
            throw new InvalidCredentialsException();
        }
        AuthenticatedUser user = loadActiveUser(row.id())
                .orElseThrow(InvalidCredentialsException::new);
        Token token = jwtService.issue(user);
        return new LoginResponse(
                token.token(),
                "Bearer",
                token.expiresAt(),
                user,
                user.permissions());
    }

    public Optional<AuthenticatedUser> findActiveByUsername(String username) {
        if (username == null || username.isBlank()) {
            return Optional.empty();
        }
        return findAccount(username.trim())
                .filter(AccountRow::active)
                .flatMap(row -> loadActiveUser(row.id()));
    }

    public Optional<AuthenticatedUser> findActiveById(UUID id) {
        if (id == null) {
            return Optional.empty();
        }
        return loadActiveUser(id);
    }

    private Optional<AccountRow> findAccount(String username) {
        List<AccountRow> rows = jdbcTemplate.query("""
                SELECT id, username, password_hash, full_name, email, active
                FROM _sys_users
                WHERE username = ?
                """, (rs, rowNum) -> new AccountRow(
                        rs.getObject("id", UUID.class),
                        rs.getString("username"),
                        rs.getString("password_hash"),
                        rs.getString("full_name"),
                        rs.getString("email"),
                        rs.getBoolean("active")), username);
        return rows.stream().findFirst();
    }

    private Optional<AuthenticatedUser> loadActiveUser(UUID id) {
        List<AccountRow> rows = jdbcTemplate.query("""
                SELECT id, username, password_hash, full_name, email, active
                FROM _sys_users
                WHERE id = ?
                """, (rs, rowNum) -> new AccountRow(
                        rs.getObject("id", UUID.class),
                        rs.getString("username"),
                        rs.getString("password_hash"),
                        rs.getString("full_name"),
                        rs.getString("email"),
                        rs.getBoolean("active")), id);
        AccountRow row = rows.stream().findFirst().orElse(null);
        if (row == null || !row.active()) {
            return Optional.empty();
        }

        List<String> roles = jdbcTemplate.query("""
                SELECT r.role_code
                FROM _sys_roles r
                JOIN _sys_user_roles ur ON ur.role_id = r.id
                WHERE ur.user_id = ?
                ORDER BY r.role_code
                """, (rs, rowNum) -> rs.getString("role_code"), id);
        boolean superAdmin = roles.stream().anyMatch("SUPER_ADMIN"::equals);

        Map<String, ModulePermission> permissions = new LinkedHashMap<>();
        List<PermissionGrant> grants = jdbcTemplate.query("""
                SELECT p.module_name, p.can_create, p.can_read, p.can_update, p.can_delete
                FROM _sys_module_permissions p
                WHERE p.role_code IN (
                    SELECT r.role_code
                    FROM _sys_roles r
                    JOIN _sys_user_roles ur ON ur.role_id = r.id
                    WHERE ur.user_id = ?
                )
                ORDER BY p.module_name
                """, (rs, rowNum) -> new PermissionGrant(
                        rs.getString("module_name"),
                        new ModulePermission(
                                rs.getBoolean("can_create"),
                                rs.getBoolean("can_read"),
                                rs.getBoolean("can_update"),
                                rs.getBoolean("can_delete"))), id);
        for (PermissionGrant grant : grants) {
            permissions.merge(grant.moduleName(), grant.permission(), ModulePermission::or);
        }

        return Optional.of(new AuthenticatedUser(
                row.id(),
                row.username(),
                row.fullName(),
                row.email(),
                row.active(),
                List.copyOf(new ArrayList<>(roles)),
                superAdmin,
                Map.copyOf(permissions)));
    }

    private record AccountRow(
            UUID id,
            String username,
            String passwordHash,
            String fullName,
            String email,
            boolean active) {}

    private record PermissionGrant(String moduleName, ModulePermission permission) {}

    /** Login response: bearer token, expiry and the user profile with allowed modules. */
    public record LoginResponse(
            String token,
            String tokenType,
            Instant expiresAt,
            AuthenticatedUser user,
            Map<String, ModulePermission> permissions) {}
}
