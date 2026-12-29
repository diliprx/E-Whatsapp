package com.freshmart.inventory;

import com.freshmart.catalogue.Unit;
import com.freshmart.identity.AdminPrincipal;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/admin/inventory")
public class InventoryController {
    public record AdjustRequest(@NotNull InventoryService.Kind kind, @NotNull @Positive @Digits(integer = 10, fraction = 3) BigDecimal quantity, @NotBlank @Size(max = 8) String unit,
                                @NotBlank @Size(max = 300) String reason, @Size(min = 8, max = 100) String idempotencyKey) {}
    public record ThresholdRequest(@NotNull @PositiveOrZero @Digits(integer = 10, fraction = 3) BigDecimal quantity, @NotBlank @Size(max = 8) String unit) {}

    private final InventoryService service;

    public InventoryController(InventoryService service) { this.service = service; }

    @GetMapping
    @PreAuthorize("hasAuthority('INVENTORY_VIEW')")
    public List<Map<String, Object>> stock(@AuthenticationPrincipal AdminPrincipal p, @RequestParam(defaultValue = "false") boolean lowOnly,
                                           @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "50") int size) {
        return service.stock(p, lowOnly, page, size);
    }

    @PostMapping("/{productId}/adjust")
    @PreAuthorize("hasAuthority('INVENTORY_ADJUST')")
    public Map<String, BigDecimal> adjust(@AuthenticationPrincipal AdminPrincipal p, @PathVariable UUID productId, @Valid @RequestBody AdjustRequest r) {
        var after = service.adjust(p, productId, r.kind(), r.quantity(), Unit.parse(r.unit()), r.reason(), r.idempotencyKey());
        return Map.of("onHand", after.onHand(), "reserved", after.reserved());
    }

    @PutMapping("/{productId}/reorder-threshold")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize("hasAuthority('INVENTORY_ADJUST')")
    public void threshold(@AuthenticationPrincipal AdminPrincipal p, @PathVariable UUID productId, @Valid @RequestBody ThresholdRequest r) {
        service.setReorderThreshold(p, productId, r.quantity(), Unit.parse(r.unit()));
    }

    @GetMapping("/{productId}/movements")
    @PreAuthorize("hasAuthority('INVENTORY_VIEW')")
    public List<Map<String, Object>> movements(@AuthenticationPrincipal AdminPrincipal p, @PathVariable UUID productId,
                                               @RequestParam(required = false) Instant before, @RequestParam(defaultValue = "50") int limit) {
        return service.movements(p, productId, before, limit);
    }
}
