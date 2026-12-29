package com.freshmart.expense;

import com.freshmart.identity.AdminPrincipal;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.*;

@RestController
@RequestMapping("/api/v1/admin/expenses")
public class ExpenseController {
    public record ExpenseRequest(@NotBlank String category, @NotNull BigDecimal amount, @NotBlank String paidVia, @NotNull LocalDate date,
                                 @NotBlank @Size(max = 200) String description, @Size(max = 100) String receiptRef) {}
    public record VoidRequest(@NotBlank @Size(max = 300) String reason) {}
    private final ExpenseService service;

    public ExpenseController(ExpenseService service) { this.service = service; }

    @GetMapping
    @PreAuthorize("hasAuthority('FINANCE_VIEW')")
    public List<ExpenseService.ExpenseView> list(@AuthenticationPrincipal AdminPrincipal p, @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "50") int size) {
        return service.list(p.storeId(), page, size);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('EXPENSE_RECORD')")
    public Map<String, UUID> record(@AuthenticationPrincipal AdminPrincipal p, @Valid @RequestBody ExpenseRequest r) {
        return Map.of("id", service.record(p, r.category(), r.amount(), r.paidVia(), r.date(), r.description(), r.receiptRef()));
    }

    @PostMapping("/{id}/void")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize("hasAuthority('EXPENSE_CORRECT') and @mfaGuard.recent(authentication)")
    public void voidExpense(@AuthenticationPrincipal AdminPrincipal p, @PathVariable UUID id, @Valid @RequestBody VoidRequest r) { service.voidExpense(p, id, r.reason()); }
}
