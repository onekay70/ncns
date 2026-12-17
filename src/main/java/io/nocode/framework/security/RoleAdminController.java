package io.nocode.framework.security;

import io.nocode.framework.security.AccessAdminService.RoleRequest;
import io.nocode.framework.security.AccessAdminService.RoleView;
import java.net.URI;
import java.util.List;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Role administration API ({@code SUPER_ADMIN} only, enforced by {@link SecurityConfig}).
 *
 * <ul>
 *   <li>{@code GET    /api/sys/roles} lists roles with their assigned user counts.</li>
 *   <li>{@code POST   /api/sys/roles} creates a role (201).</li>
 *   <li>{@code PUT    /api/sys/roles/{roleCode}} renames a role; the code is immutable.</li>
 *   <li>{@code DELETE /api/sys/roles/{roleCode}} deletes an unassigned role (204).</li>
 * </ul>
 */
@RestController
@RequestMapping(path = "/api/sys/roles", produces = MediaType.APPLICATION_JSON_VALUE)
public class RoleAdminController {

    private final AccessAdminService accessAdminService;

    public RoleAdminController(AccessAdminService accessAdminService) {
        this.accessAdminService = accessAdminService;
    }

    @GetMapping
    public List<RoleView> listRoles() {
        return accessAdminService.listRoles();
    }

    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<RoleView> createRole(@RequestBody RoleRequest request) {
        RoleView created = accessAdminService.createRole(request);
        URI location = URI.create("/api/sys/roles/" + created.roleCode());
        return ResponseEntity.created(location).body(created);
    }

    @PutMapping(path = "/{roleCode}", consumes = MediaType.APPLICATION_JSON_VALUE)
    public RoleView updateRole(@PathVariable String roleCode, @RequestBody RoleRequest request) {
        return accessAdminService.updateRole(roleCode, request);
    }

    @DeleteMapping("/{roleCode}")
    public ResponseEntity<Void> deleteRole(@PathVariable String roleCode) {
        accessAdminService.deleteRole(roleCode);
        return ResponseEntity.noContent().build();
    }
}
