package com.freshmart.supplier;

import com.freshmart.identity.AdminPrincipal;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/admin/suppliers")
public class SupplierController {
    public record SupplierRequest(@NotBlank @Size(max = 150) String name, @Size(max = 120) String contactName, @Size(max = 20) String phone,
                                  @Size(max = 1000) String notes, Boolean active) {}
    private final SupplierService service;

    public SupplierController(SupplierService service) { this.service = service; }

    @GetMapping
    @PreAuthorize("hasAuthority('SUPPLIER_MANAGE')")
    public List<SupplierService.SupplierView> list(@AuthenticationPrincipal AdminPrincipal p, @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "50") int size) {
        return service.list(p, page, size);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('SUPPLIER_MANAGE')")
    public Map<String, UUID> create(@AuthenticationPrincipal AdminPrincipal p, @Valid @RequestBody SupplierRequest r) {
        return Map.of("id", service.create(p, r.name(), r.contactName(), r.phone(), r.notes()));
    }

    @PutMapping("/{id}")
    @PreAuthorize("hasAuthority('SUPPLIER_MANAGE')")
    public void update(@AuthenticationPrincipal AdminPrincipal p, @PathVariable UUID id, @Valid @RequestBody SupplierRequest r) {
        service.update(p, id, r.name(), r.contactName(), r.phone(), r.notes(), r.active() == null || r.active());
    }
}
