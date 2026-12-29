package com.freshmart.privacy;

import com.freshmart.identity.AdminPrincipal;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.UUID;

/** Both actions need a fresh authenticator code. Export is for the owner/manager answering a customer's request; erasure is owner-only and irreversible. */
@RestController
@RequestMapping("/api/v1/admin/customers/{id}")
public class PrivacyController {
    public record EraseRequest(@NotBlank @Size(min = 3, max = 300) String reason, @NotBlank String confirm) {}
    private final PrivacyService service;

    public PrivacyController(PrivacyService service) { this.service = service; }

    @GetMapping("/export")
    @PreAuthorize("hasAuthority('CUSTOMER_DATA_EXPORT') and @mfaGuard.recent(authentication)")
    public PrivacyService.Export export(@AuthenticationPrincipal AdminPrincipal p, @PathVariable UUID id) { return service.export(p, id); }

    @PostMapping("/erase")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize("hasAuthority('CUSTOMER_ERASE') and @mfaGuard.recent(authentication)")
    public void erase(@AuthenticationPrincipal AdminPrincipal p, @PathVariable UUID id, @Valid @RequestBody EraseRequest r) {
        if (!"ERASE".equals(r.confirm())) throw com.freshmart.common.ApiException.badRequest("CONFIRMATION_REQUIRED", "Type ERASE to confirm");
        service.erase(p, id, r.reason());
    }
}
