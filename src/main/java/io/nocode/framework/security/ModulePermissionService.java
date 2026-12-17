package io.nocode.framework.security;

import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;

/**
 * Enforces per-module CRUD grants for the current user. SUPER_ADMIN bypasses the check;
 * all other users use the permissions loaded from {@code _sys_module_permissions} for the
 * current request.
 */
@Service
public class ModulePermissionService {

    public void require(String moduleName, PermissionAction action) {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null
                || !authentication.isAuthenticated()
                || !(authentication.getPrincipal() instanceof AuthenticatedUser user)) {
            throw new AccessDeniedException("Authentication is required.");
        }
        if (!user.can(moduleName, action)) {
            throw new AccessDeniedException(
                    "Your roles do not grant " + action.label() + " permission on module '" + moduleName + "'.");
        }
    }
}
