package com.freshmart.finance;

import com.freshmart.identity.AdminPrincipal;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

@RestController
@RequestMapping("/api/v1/admin/reconciliations")
public class ReconciliationController {
    public record Request(@NotBlank String account, @NotNull LocalDate asOf, @NotNull BigDecimal statementBalance, @Size(max = 300) String note, Boolean postAdjustment) {}
    private final ReconciliationService service;

    public ReconciliationController(ReconciliationService service) { this.service = service; }

    @GetMapping
    @PreAuthorize("hasAuthority('RECONCILIATION_MANAGE') or hasAuthority('FINANCE_VIEW')")
    public List<ReconciliationService.View> list(@AuthenticationPrincipal AdminPrincipal p) { return service.list(p.storeId(), 100); }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('RECONCILIATION_MANAGE') and @mfaGuard.recent(authentication)")
    public ReconciliationService.View reconcile(@AuthenticationPrincipal AdminPrincipal p, @Valid @RequestBody Request r) {
        return service.reconcile(p, r.account(), r.asOf(), r.statementBalance(), r.note(), Boolean.TRUE.equals(r.postAdjustment()));
    }
}
