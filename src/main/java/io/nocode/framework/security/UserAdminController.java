package io.nocode.framework.security;

import io.nocode.framework.security.AccessAdminService.CreateUserRequest;
import io.nocode.framework.security.AccessAdminService.ResetPasswordRequest;
import io.nocode.framework.security.AccessAdminService.StatusRequest;
import io.nocode.framework.security.AccessAdminService.UpdateUserRequest;
import io.nocode.framework.security.AccessAdminService.UserView;
import java.net.URI;
import java.util.List;
import java.util.UUID;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * User administration API ({@code SUPER_ADMIN} only, enforced by {@link SecurityConfig}).
 *
 * <ul>
 *   <li>{@code GET    /api/sys/users} lists accounts with their roles.</li>
 *   <li>{@code GET    /api/sys/users/{id}} returns one account.</li>
 *   <li>{@code POST   /api/sys/users} creates an account with roles and password (201).</li>
 *   <li>{@code PUT    /api/sys/users/{id}} updates full name, email, roles and active flag.</li>
 *   <li>{@code PATCH  /api/sys/users/{id}/status} activates or deactivates an account.</li>
 *   <li>{@code POST   /api/sys/users/{id}/reset-password} replaces the password (204).</li>
 *   <li>{@code DELETE /api/sys/users/{id}} deletes an account and its role links (204).</li>
 * </ul>
 */
@RestController
@RequestMapping(path = "/api/sys/users", produces = MediaType.APPLICATION_JSON_VALUE)
public class UserAdminController {

    private final AccessAdminService accessAdminService;

    public UserAdminController(AccessAdminService accessAdminService) {
        this.accessAdminService = accessAdminService;
    }

    @GetMapping
    public List<UserView> listUsers() {
        return accessAdminService.listUsers();
    }

    @GetMapping("/{id}")
    public UserView getUser(@PathVariable UUID id) {
        return accessAdminService.getUser(id);
    }

    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<UserView> createUser(@RequestBody CreateUserRequest request) {
        UserView created = accessAdminService.createUser(request);
        URI location = URI.create("/api/sys/users/" + created.id());
        return ResponseEntity.created(location).body(created);
    }

    @PutMapping(path = "/{id}", consumes = MediaType.APPLICATION_JSON_VALUE)
    public UserView updateUser(
            @PathVariable UUID id,
            @RequestBody UpdateUserRequest request,
            Authentication authentication) {
        return accessAdminService.updateUser(id, request, callerId(authentication));
    }

    @PatchMapping(path = "/{id}/status", consumes = MediaType.APPLICATION_JSON_VALUE)
    public UserView setUserStatus(
            @PathVariable UUID id,
            @RequestBody StatusRequest request,
            Authentication authentication) {
        return accessAdminService.setUserActive(id, request == null ? null : request.active(), callerId(authentication));
    }

    @PostMapping(path = "/{id}/reset-password", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<Void> resetPassword(@PathVariable UUID id, @RequestBody ResetPasswordRequest request) {
        accessAdminService.resetPassword(id, request);
        return ResponseEntity.noContent().build();
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Void> deleteUser(@PathVariable UUID id, Authentication authentication) {
        accessAdminService.deleteUser(id, callerId(authentication));
        return ResponseEntity.noContent().build();
    }

    private static UUID callerId(Authentication authentication) {
        if (authentication != null && authentication.getPrincipal() instanceof AuthenticatedUser user) {
            return user.id();
        }
        throw new AccessDeniedException("Authentication is required.");
    }
}
