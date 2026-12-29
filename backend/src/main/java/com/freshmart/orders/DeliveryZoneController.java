package com.freshmart.orders;

import com.freshmart.identity.AdminPrincipal;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.util.*;

@RestController
@RequestMapping("/api/v1/admin/delivery-zones")
public class DeliveryZoneController {
    public record ZoneRequest(@NotBlank @Size(max = 80) String name, @NotEmpty @Size(max = 200) List<String> pincodes, @NotNull BigDecimal fee,
                              BigDecimal minOrder, BigDecimal freeAbove, Boolean active) {}
    private final DeliveryZoneService service;

    public DeliveryZoneController(DeliveryZoneService service) { this.service = service; }

    @GetMapping
    @PreAuthorize("hasAuthority('ORDER_VIEW')")
    public List<DeliveryZoneService.Zone> list(@AuthenticationPrincipal AdminPrincipal p) { return service.list(p.storeId()); }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('PRICE_UPDATE') and @mfaGuard.recent(authentication)")
    public Map<String, UUID> create(@AuthenticationPrincipal AdminPrincipal p, @Valid @RequestBody ZoneRequest r) {
        return Map.of("id", service.create(p, r.name(), r.pincodes(), r.fee(), r.minOrder(), r.freeAbove()));
    }

    @PutMapping("/{id}")
    @PreAuthorize("hasAuthority('PRICE_UPDATE') and @mfaGuard.recent(authentication)")
    public void update(@AuthenticationPrincipal AdminPrincipal p, @PathVariable UUID id, @Valid @RequestBody ZoneRequest r) {
        service.update(p, id, r.name(), r.pincodes(), r.fee(), r.minOrder(), r.freeAbove(), r.active() == null || r.active());
    }
}
