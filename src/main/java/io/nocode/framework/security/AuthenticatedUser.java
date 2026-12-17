package io.nocode.framework.security;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Authenticated principal returned by {@code /api/auth/login} and {@code /api/auth/me}.
 *
 * <p>Role codes and merged module permissions are loaded from the database on every
 * request, so permission changes take effect immediately without issuing a new token.
 */
public record AuthenticatedUser(
        UUID id,
        String username,
        String fullName,
        String email,
        boolean active,
        List<String> roles,
        boolean superAdmin,
        Map<String, ModulePermission> permissions) {

    public boolean can(String moduleName, PermissionAction action) {
        if (superAdmin) {
            return true;
        }
        ModulePermission permission = permissions == null ? null : permissions.get(moduleName);
        return permission != null && permission.allows(action);
    }
}
