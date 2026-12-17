package io.nocode.framework.security;

import io.nocode.framework.security.AccessAdminService.PermissionMatrixView;
import io.nocode.framework.security.AccessAdminService.PermissionUpdateRequest;
import io.nocode.framework.security.AccessAdminService.RolePermissionsView;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Module permission matrix API ({@code SUPER_ADMIN} only, enforced by {@link SecurityConfig}).
 *
 * <ul>
 *   <li>{@code GET /api/sys/permissions} returns roles, modules and the current grants.</li>
 *   <li>{@code PUT /api/sys/permissions/{roleCode}} replaces every grant for one role; rows
 *       whose four flags are all false are deleted from {@code _sys_module_permissions}.</li>
 * </ul>
 */
@RestController
@RequestMapping(path = "/api/sys/permissions", produces = MediaType.APPLICATION_JSON_VALUE)
public class PermissionAdminController {

    private final AccessAdminService accessAdminService;

    public PermissionAdminController(AccessAdminService accessAdminService) {
        this.accessAdminService = accessAdminService;
    }

    @GetMapping
    public PermissionMatrixView permissionMatrix() {
        return accessAdminService.permissionMatrix();
    }

    @PutMapping(path = "/{roleCode}", consumes = MediaType.APPLICATION_JSON_VALUE)
    public RolePermissionsView updateRolePermissions(
            @PathVariable String roleCode,
            @RequestBody PermissionUpdateRequest request) {
        return accessAdminService.updateRolePermissions(roleCode, request);
    }
}
