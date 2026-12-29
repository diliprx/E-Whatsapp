package com.freshmart.purchasing;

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
@RequestMapping("/api/v1/admin/purchases")
public class PurchasingController {
    public record ItemRequest(@NotNull UUID productId, @NotNull @Positive @Digits(integer = 10, fraction = 3) BigDecimal quantity, @NotBlank @Size(max = 8) String unit,
                              @NotNull @Positive @Digits(integer = 10, fraction = 2) BigDecimal lineCost) {}
    public record PurchaseRequest(@NotBlank String type, UUID supplierId, String paidVia, @Size(max = 60) String invoiceNo, @NotNull LocalDate date,
                                  @NotEmpty @Size(max = 100) List<@Valid ItemRequest> items) {}
    public record VoidRequest(@NotBlank @Size(max = 300) String reason) {}
    private final PurchaseService service;

    public PurchasingController(PurchaseService service) { this.service = service; }

    @GetMapping
    @PreAuthorize("hasAuthority('FINANCE_VIEW') or hasAuthority('SUPPLIER_MANAGE')")
    public List<PurchaseService.PurchaseView> list(@AuthenticationPrincipal AdminPrincipal p, @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "50") int size) {
        return service.list(p.storeId(), page, size);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('SUPPLIER_MANAGE') and hasAuthority('INVENTORY_ADJUST')")
    public Map<String, UUID> record(@AuthenticationPrincipal AdminPrincipal p, @Valid @RequestBody PurchaseRequest r) {
        return Map.of("id", service.record(p, r.type(), r.supplierId(), r.paidVia(), r.invoiceNo(), r.date(),
                r.items().stream().map(i -> new PurchaseService.Item(i.productId(), i.quantity(), i.unit(), i.lineCost())).toList()));
    }

    @PostMapping("/{id}/void")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize("hasAuthority('EXPENSE_CORRECT') and @mfaGuard.recent(authentication)")
    public void voidPurchase(@AuthenticationPrincipal AdminPrincipal p, @PathVariable UUID id, @Valid @RequestBody VoidRequest r) { service.voidPurchase(p, id, r.reason()); }
}
