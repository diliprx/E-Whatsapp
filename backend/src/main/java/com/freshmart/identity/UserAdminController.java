package com.freshmart.identity;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.UUID;

/** Request DTOs are explicit records (no entity binding => no mass assignment). Mutations need USER_MANAGE + fresh MFA. */
@RestController
@RequestMapping("/api/v1/admin/users")
public class UserAdminController {
    public record CreateUser(@NotBlank @Size(max = 254) String email, @NotBlank @Size(max = 120) String displayName,
                             @NotBlank @Size(max = 128) String temporaryPassword, @NotEmpty @Size(max = 7) List<@Size(max = 40) String> roles,
                             @Size(max = 20) String phone) {}
    public record PhoneRequest(@NotBlank @Size(max = 20) String phone) {}
    public record RolesRequest(@NotEmpty @Size(max = 7) List<@Size(max = 40) String> roles) {}
    public record PasswordRequest(@NotBlank @Size(max = 128) String temporaryPassword) {}

    private final UserAdminService service;

    public UserAdminController(UserAdminService service) { this.service = service; }

    @GetMapping
    @PreAuthorize("hasAnyAuthority('USER_VIEW','USER_MANAGE')")
    public List<UserAdminService.UserView> list(@AuthenticationPrincipal AdminPrincipal p,
                                                @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "50") int size) {
        return service.list(p, page, size);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('USER_MANAGE') and @mfaGuard.recent(authentication)")
    public UserAdminService.UserView create(@AuthenticationPrincipal AdminPrincipal p, @Valid @RequestBody CreateUser r) {
        return service.create(p, r.email(), r.displayName(), r.temporaryPassword(), r.roles(), r.phone());
    }

    @PutMapping("/{id}/phone")
    @PreAuthorize("hasAuthority('USER_MANAGE') and @mfaGuard.recent(authentication)")
    public UserAdminService.UserView setPhone(@AuthenticationPrincipal AdminPrincipal p, @PathVariable UUID id, @Valid @RequestBody PhoneRequest r) {
        return service.setPhone(p, id, r.phone());
    }

    @PutMapping("/{id}/roles")
    @PreAuthorize("hasAuthority('USER_MANAGE') and @mfaGuard.recent(authentication)")
    public UserAdminService.UserView roles(@AuthenticationPrincipal AdminPrincipal p, @PathVariable UUID id, @Valid @RequestBody RolesRequest r) {
        return service.setRoles(p, id, r.roles());
    }

    @PostMapping("/{id}/disable")
    @PreAuthorize("hasAuthority('USER_MANAGE') and @mfaGuard.recent(authentication)")
    public UserAdminService.UserView disable(@AuthenticationPrincipal AdminPrincipal p, @PathVariable UUID id) {
        return service.setStatus(p, id, false);
    }

    @PostMapping("/{id}/enable")
    @PreAuthorize("hasAuthority('USER_MANAGE') and @mfaGuard.recent(authentication)")
    public UserAdminService.UserView enable(@AuthenticationPrincipal AdminPrincipal p, @PathVariable UUID id) {
        return service.setStatus(p, id, true);
    }

    @PostMapping("/{id}/reset-mfa")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize("hasAuthority('USER_MANAGE') and @mfaGuard.recent(authentication)")
    public void resetMfa(@AuthenticationPrincipal AdminPrincipal p, @PathVariable UUID id) { service.resetMfa(p, id); }

    @PostMapping("/{id}/reset-password")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize("hasAuthority('USER_MANAGE') and @mfaGuard.recent(authentication)")
    public void resetPassword(@AuthenticationPrincipal AdminPrincipal p, @PathVariable UUID id, @Valid @RequestBody PasswordRequest r) {
        service.resetPassword(p, id, r.temporaryPassword());
    }
}
