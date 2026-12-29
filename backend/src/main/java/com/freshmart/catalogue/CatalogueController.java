package com.freshmart.catalogue;

import com.freshmart.catalogue.CatalogueRepository.CategoryRow;
import com.freshmart.identity.AdminPrincipal;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Staff-only catalogue administration. DTO records only (no entity binding), unit/price validation lives in the service. */
@RestController
@RequestMapping("/api/v1/admin/catalogue")
public class CatalogueController {
    public record CategoryRequest(@Size(max = 60) String slug, @NotBlank @Size(max = 100) String name, Map<@Size(max = 5) String, @Size(max = 100) String> names, Integer sortOrder, Boolean active) {}
    public record ProductRequest(@Size(max = 40) String sku, @NotNull UUID categoryId, @NotBlank @Size(max = 150) String name, @Size(max = 2000) String description,
                                 String unitType, BigDecimal price, BigDecimal costPrice, String taxClass, BigDecimal gstRate, @Size(max = 8) String hsnCode, Boolean active) {}
    public record PriceRequest(@NotNull BigDecimal price, @Size(max = 200) String reason, Boolean confirmLargeChange) {}
    public record SheetItem(@NotNull UUID productId, @NotNull BigDecimal price) {}
    public record SheetRequest(@NotEmpty @Size(max = 200) List<@Valid SheetItem> items, Boolean confirmLargeChange) {}
    public record TranslationRequest(@NotBlank @Size(max = 150) String name, @Size(max = 2000) String description, Boolean reviewedByHuman) {}
    public record AliasRequest(@NotBlank @Size(max = 80) String alias, @Size(max = 5) String lang) {}

    private final CatalogueService service;

    public CatalogueController(CatalogueService service) { this.service = service; }

    @GetMapping("/categories")
    @PreAuthorize("hasAuthority('PRODUCT_VIEW')")
    public List<CategoryRow> categories(@AuthenticationPrincipal AdminPrincipal p) { return service.categories(p); }

    @PostMapping("/categories")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('PRODUCT_MANAGE')")
    public Map<String, UUID> createCategory(@AuthenticationPrincipal AdminPrincipal p, @Valid @RequestBody CategoryRequest r) {
        return Map.of("id", service.createCategory(p, r.slug(), r.name(), r.names(), r.sortOrder() == null ? 0 : r.sortOrder()));
    }

    @PutMapping("/categories/{id}")
    @PreAuthorize("hasAuthority('PRODUCT_MANAGE')")
    public void updateCategory(@AuthenticationPrincipal AdminPrincipal p, @PathVariable UUID id, @Valid @RequestBody CategoryRequest r) {
        service.updateCategory(p, id, r.name(), r.names(), r.sortOrder() == null ? 0 : r.sortOrder(), r.active() == null || r.active());
    }

    @GetMapping("/products")
    @PreAuthorize("hasAuthority('PRODUCT_VIEW')")
    public List<CatalogueService.ProductView> products(@AuthenticationPrincipal AdminPrincipal p, @RequestParam(required = false) String q,
            @RequestParam(required = false) UUID categoryId, @RequestParam(required = false) Boolean active,
            @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "50") int size) {
        return service.products(p, q, categoryId, active, page, size);
    }

    @GetMapping("/products/{id}")
    @PreAuthorize("hasAuthority('PRODUCT_VIEW')")
    public CatalogueService.ProductView product(@AuthenticationPrincipal AdminPrincipal p, @PathVariable UUID id) { return service.product(p, id); }

    @PostMapping("/products")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('PRODUCT_MANAGE') and @mfaGuard.recent(authentication)")
    public Map<String, UUID> create(@AuthenticationPrincipal AdminPrincipal p, @Valid @RequestBody ProductRequest r) {
        if (r.sku() == null || r.unitType() == null) throw com.freshmart.common.ApiException.badRequest("VALIDATION_FAILED", "Invalid fields: sku, unitType");
        return Map.of("id", service.createProduct(p, r.sku(), r.categoryId(), r.name(), r.description(), unitType(r.unitType()), r.price(),
                r.costPrice(), r.taxClass(), r.gstRate(), r.hsnCode()));
    }

    @PutMapping("/products/{id}")
    @PreAuthorize("hasAuthority('PRODUCT_MANAGE')")
    public CatalogueService.ProductView update(@AuthenticationPrincipal AdminPrincipal p, @PathVariable UUID id, @Valid @RequestBody ProductRequest r) {
        return service.updateProduct(p, id, r.categoryId(), r.name(), r.description(), r.costPrice(), r.taxClass(), r.gstRate(), r.hsnCode(),
                r.active() == null || r.active());
    }

    @PutMapping("/products/{id}/price")
    @PreAuthorize("hasAuthority('PRICE_UPDATE') and @mfaGuard.recent(authentication)")
    public void price(@AuthenticationPrincipal AdminPrincipal p, @PathVariable UUID id, @Valid @RequestBody PriceRequest r) {
        service.updatePrice(p, id, r.price(), r.reason(), Boolean.TRUE.equals(r.confirmLargeChange()));
    }

    @PutMapping("/prices/daily")
    @PreAuthorize("hasAuthority('PRICE_UPDATE') and @mfaGuard.recent(authentication)")
    public Map<String, Integer> daily(@AuthenticationPrincipal AdminPrincipal p, @Valid @RequestBody SheetRequest r) {
        return Map.of("changed", service.updateDailyPrices(p, r.items().stream().map(i -> new CatalogueService.PriceChange(i.productId(), i.price())).toList(), Boolean.TRUE.equals(r.confirmLargeChange())));
    }

    @GetMapping("/products/{id}/price-history")
    @PreAuthorize("hasAuthority('PRICE_UPDATE') or hasAuthority('FINANCE_VIEW')")
    public List<Map<String, Object>> history(@AuthenticationPrincipal AdminPrincipal p, @PathVariable UUID id) { return service.priceHistory(p, id); }

    @PutMapping("/products/{id}/translations/{lang}")
    @PreAuthorize("hasAuthority('PRODUCT_MANAGE')")
    public void translation(@AuthenticationPrincipal AdminPrincipal p, @PathVariable UUID id, @PathVariable String lang, @Valid @RequestBody TranslationRequest r) {
        service.putTranslation(p, id, lang, r.name(), r.description(), Boolean.TRUE.equals(r.reviewedByHuman()));
    }

    @PostMapping("/products/{id}/aliases")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('PRODUCT_MANAGE')")
    public Map<String, UUID> alias(@AuthenticationPrincipal AdminPrincipal p, @PathVariable UUID id, @Valid @RequestBody AliasRequest r) {
        return Map.of("id", service.addAlias(p, id, r.alias(), r.lang()));
    }

    @DeleteMapping("/products/{id}/aliases/{aliasId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize("hasAuthority('PRODUCT_MANAGE')")
    public void removeAlias(@AuthenticationPrincipal AdminPrincipal p, @PathVariable UUID id, @PathVariable UUID aliasId) { service.removeAlias(p, id, aliasId); }

    private static UnitType unitType(String s) {
        try { return UnitType.valueOf(s); } catch (IllegalArgumentException e) {
            throw com.freshmart.common.ApiException.badRequest("INVALID_UNIT_TYPE", "unitType must be WEIGHT, VOLUME or COUNT");
        }
    }
}
