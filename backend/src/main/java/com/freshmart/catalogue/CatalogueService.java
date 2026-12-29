package com.freshmart.catalogue;

import com.freshmart.audit.AuditService;
import com.freshmart.common.ApiException;
import com.freshmart.identity.AdminPrincipal;
import com.freshmart.catalogue.CatalogueRepository.*;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.util.*;

/**
 * Catalogue rules. The backend is the only authority on prices: every change is compare-and-set under a row lock,
 * recorded in the append-only price history and the audit log in the SAME transaction.
 */
@Service
public class CatalogueService {
    public record ProductInfo(UUID id, String name, UnitType unitType, boolean active) {}
    public record PriceChange(UUID productId, BigDecimal price) {}
    public record ProductView(UUID id, String sku, UUID categoryId, String name, String description, String unitType, String baseUnit,
                              BigDecimal priceUnitQty, BigDecimal sellingPrice, BigDecimal costPrice, String taxClass, BigDecimal gstRate,
                              String hsnCode, boolean active, java.time.Instant priceUpdatedAt, boolean taxConfigured,
                              List<TranslationRow> translations, List<AliasRow> aliases) {}

    private static final BigDecimal LARGE_CHANGE = new BigDecimal("0.50");   // >50% move needs explicit confirmation (fat-finger guard)
    private static final BigDecimal MAX_PRICE = new BigDecimal("1000000");
    private final CatalogueRepository repo;
    private final AuditService audit;
    private final ObjectMapper mapper;
    private final Clock clock;
    private final org.springframework.context.ApplicationEventPublisher events;

    public CatalogueService(CatalogueRepository repo, AuditService audit, ObjectMapper mapper, Clock clock, org.springframework.context.ApplicationEventPublisher events) {
        this.events = events;
        this.repo = repo; this.audit = audit; this.mapper = mapper; this.clock = clock;
    }

    // ------------------------------------------------------------ categories
    @Transactional(readOnly = true)
    public List<CategoryRow> categories(AdminPrincipal p) { return repo.categories(p.storeId()); }

    @Transactional
    public UUID createCategory(AdminPrincipal p, String slug, String name, Map<String, String> i18n, int sort) {
        UUID id = UUID.randomUUID();
        try {
            repo.insertCategory(p.storeId(), id, slug, name.trim(), i18nJson(i18n), sort);
        } catch (DuplicateKeyException e) { throw ApiException.conflict("SLUG_EXISTS", "Category slug already exists"); }
        audit.record(p.userId(), p.email(), "CATEGORY_CREATED", "category", id.toString(), Map.of("slug", slug));
        return id;
    }

    @Transactional
    public void updateCategory(AdminPrincipal p, UUID id, String name, Map<String, String> i18n, int sort, boolean active) {
        if (repo.updateCategory(p.storeId(), id, name.trim(), i18nJson(i18n), sort, active) == 0) throw ApiException.notFound("Category");
        audit.record(p.userId(), p.email(), "CATEGORY_UPDATED", "category", id.toString(), Map.of("active", active));
    }

    private String i18nJson(Map<String, String> i18n) {
        Map<String, String> clean = new TreeMap<>();
        if (i18n != null) i18n.forEach((k, v) -> {
            TextNormalizer.requireLang(k);
            if (v == null || v.isBlank() || v.length() > 100) throw ApiException.badRequest("INVALID_TRANSLATION", "Translated category names must be 1-100 characters");
            clean.put(k, v.trim());
        });
        return mapper.writeValueAsString(clean);
    }

    // ------------------------------------------------------------ products
    @Transactional
    public UUID createProduct(AdminPrincipal p, String sku, UUID categoryId, String name, String description, UnitType type,
                              BigDecimal price, BigDecimal cost, String taxClass, BigDecimal gst, String hsn) {
        requireCategory(p, categoryId);
        BigDecimal sell = money(price, "price");
        BigDecimal cst = cost == null ? null : money(cost, "costPrice");
        Tax tax = tax(taxClass, gst);
        UUID id = UUID.randomUUID();
        try {
            repo.insertProduct(p.storeId(), id, sku, categoryId, name.trim(), description, type, type.defaultPriceUnitQty(), sell, cst, tax.cls, tax.rate, blankToNull(hsn));
        } catch (DuplicateKeyException e) { throw ApiException.conflict("SKU_EXISTS", "SKU already exists"); }
        var now = clock.instant();
        repo.insertPriceHistory(p.storeId(), id, "SELLING", null, sell, "INITIAL", p.userId(), now);
        if (cst != null) repo.insertPriceHistory(p.storeId(), id, "COST", null, cst, "INITIAL", p.userId(), now);
        audit.record(p.userId(), p.email(), "PRODUCT_CREATED", "product", id.toString(), Map.of("sku", sku, "unitType", type.name(), "price", sell));
        events.publishEvent(new ProductChanged(p.storeId(), id));
        return id;
    }

    @Transactional(readOnly = true)
    public ProductView product(AdminPrincipal p, UUID id) {
        ProductRow r = repo.product(p.storeId(), id).orElseThrow(() -> ApiException.notFound("Product"));
        return view(p, r, true);
    }

    @Transactional(readOnly = true)
    public List<ProductView> products(AdminPrincipal p, String q, UUID category, Boolean active, int page, int size) {
        int sz = Math.max(1, Math.min(size, 100));
        String query = (q == null || q.isBlank()) ? null : q.trim().substring(0, Math.min(q.trim().length(), 80));
        return repo.products(p.storeId(), query, category, active, sz, Math.max(0, page) * sz).stream().map(r -> view(p, r, false)).toList();
    }

    @Transactional
    public ProductView updateProduct(AdminPrincipal p, UUID id, UUID categoryId, String name, String description, BigDecimal cost,
                                     String taxClass, BigDecimal gst, String hsn, boolean active) {
        ProductRow old = repo.productForUpdate(p.storeId(), id).orElseThrow(() -> ApiException.notFound("Product"));
        requireCategory(p, categoryId);
        BigDecimal cst = cost == null ? null : money(cost, "costPrice");
        Tax tax = tax(taxClass, gst);
        repo.updateProduct(p.storeId(), id, categoryId, name.trim(), description, cst, tax.cls, tax.rate, blankToNull(hsn), active);
        if (!Objects.equals(scale(old.costPrice()), scale(cst)) && cst != null)
            repo.insertPriceHistory(p.storeId(), id, "COST", old.costPrice(), cst, "UPDATE", p.userId(), clock.instant());
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("active", active); d.put("taxClass", tax.cls);
        if (old.active() != active) d.put("activeChanged", true);
        audit.record(p.userId(), p.email(), "PRODUCT_UPDATED", "product", id.toString(), d);
        events.publishEvent(new ProductChanged(p.storeId(), id));
        return view(p, repo.product(p.storeId(), id).orElseThrow(), true);
    }

    // ------------------------------------------------------------ prices
    @Transactional
    public void updatePrice(AdminPrincipal p, UUID id, BigDecimal newPrice, String reason, boolean confirmLarge) {
        applyPrice(p, id, money(newPrice, "price"), reason == null ? "PRICE_UPDATE" : reason, confirmLarge, new ArrayList<>(), true);
    }

    /** Daily price sheet: all-or-nothing. Rows are locked in id order so concurrent sheets cannot deadlock. */
    @Transactional
    public int updateDailyPrices(AdminPrincipal p, List<PriceChange> changes, boolean confirmLarge) {
        if (changes == null || changes.isEmpty() || changes.size() > 200) throw ApiException.badRequest("INVALID_PRICE_SHEET", "Price sheet must contain 1-200 items");
        if (changes.stream().map(PriceChange::productId).distinct().count() != changes.size()) throw ApiException.badRequest("DUPLICATE_PRODUCT", "A product appears twice in the price sheet");
        List<PriceChange> ordered = changes.stream().sorted(Comparator.comparing(PriceChange::productId)).toList();
        List<UUID> large = new ArrayList<>();
        int changed = 0;
        for (PriceChange c : ordered) if (applyPrice(p, c.productId(), money(c.price(), "price"), "DAILY_PRICE", confirmLarge, large, false)) changed++;
        if (!large.isEmpty()) throw ApiException.conflict("LARGE_PRICE_CHANGE", large.size() + " price(s) changed by more than 50%; resubmit with confirmLargeChange=true after checking");
        return changed;
    }

    private boolean applyPrice(AdminPrincipal p, UUID id, BigDecimal price, String reason, boolean confirm, List<UUID> flaggedLarge, boolean failFast) {
        ProductRow old = repo.productForUpdate(p.storeId(), id).orElseThrow(() -> ApiException.notFound("Product"));
        if (old.sellingPrice().compareTo(price) == 0) return false;
        if (!confirm && old.sellingPrice().signum() > 0) {
            BigDecimal delta = price.subtract(old.sellingPrice()).abs().divide(old.sellingPrice(), 4, RoundingMode.HALF_UP);
            if (delta.compareTo(LARGE_CHANGE) > 0) {
                flaggedLarge.add(id);
                if (failFast) throw ApiException.conflict("LARGE_PRICE_CHANGE", "Price changes by more than 50%; resubmit with confirmLargeChange=true after checking");
                return false;      // price sheet: finish scanning, then reject the whole sheet (transaction rolls back)
            }
        }
        var now = clock.instant();
        repo.updateSellingPrice(p.storeId(), id, price, now);
        repo.insertPriceHistory(p.storeId(), id, "SELLING", old.sellingPrice(), price, reason.substring(0, Math.min(reason.length(), 200)), p.userId(), now);
        audit.record(p.userId(), p.email(), "PRODUCT_PRICE_CHANGED", "product", id.toString(), Map.of("old", old.sellingPrice(), "new", price, "reason", reason));
        return true;
    }

    @Transactional(readOnly = true)
    public List<Map<String, Object>> priceHistory(AdminPrincipal p, UUID id) {
        repo.product(p.storeId(), id).orElseThrow(() -> ApiException.notFound("Product"));
        return repo.priceHistory(p.storeId(), id, 100);
    }

    // ------------------------------------------------------------ translations / aliases
    @Transactional
    public void putTranslation(AdminPrincipal p, UUID id, String lang, String name, String description, boolean reviewedByHuman) {
        TextNormalizer.requireLang(lang);
        repo.product(p.storeId(), id).orElseThrow(() -> ApiException.notFound("Product"));
        repo.upsertTranslation(p.storeId(), id, lang, name.trim(), description, reviewedByHuman, p.userId(), clock.instant());
        audit.record(p.userId(), p.email(), "PRODUCT_TRANSLATION_SET", "product", id.toString(), Map.of("lang", lang, "reviewed", reviewedByHuman));
        events.publishEvent(new ProductChanged(p.storeId(), id));
    }

    @Transactional
    public UUID addAlias(AdminPrincipal p, UUID id, String alias, String lang) {
        repo.product(p.storeId(), id).orElseThrow(() -> ApiException.notFound("Product"));
        if (lang != null) TextNormalizer.requireLang(lang);
        String norm = TextNormalizer.alias(alias);
        UUID aid = UUID.randomUUID();
        try {
            repo.insertAlias(p.storeId(), id, aid, alias.trim(), norm, lang, p.userId());
        } catch (DuplicateKeyException e) { throw ApiException.conflict("ALIAS_EXISTS", "Alias already exists for this product"); }
        audit.record(p.userId(), p.email(), "PRODUCT_ALIAS_ADDED", "product", id.toString(), Map.of("alias", norm));
        events.publishEvent(new ProductChanged(p.storeId(), id));
        return aid;
    }

    @Transactional
    public void removeAlias(AdminPrincipal p, UUID id, UUID aliasId) {
        if (repo.deleteAlias(p.storeId(), id, aliasId) == 0) throw ApiException.notFound("Alias");
        audit.record(p.userId(), p.email(), "PRODUCT_ALIAS_REMOVED", "product", id.toString(), Map.of("aliasId", aliasId.toString()));
        events.publishEvent(new ProductChanged(p.storeId(), id));
    }

    // ------------------------------------------------------------ cross-module lookup (inventory, later cart/order)
    @Transactional(readOnly = true)
    public ProductInfo info(UUID storeId, UUID productId) {
        ProductRow r = repo.product(storeId, productId).orElseThrow(() -> ApiException.notFound("Product"));
        return new ProductInfo(r.id(), r.name(), UnitType.valueOf(r.unitType()), r.active());
    }

    public record ShopProduct(UUID id, String name, UnitType unitType, BigDecimal price, BigDecimal priceUnitQty) {}

    /** Customer-facing search (chat): active products only, name in the customer's language when a translation exists. */
    @Transactional(readOnly = true)
    public List<ShopProduct> shopSearch(UUID storeId, String q, String lang, int limit) {
        String query = q == null ? "" : q.trim();
        if (query.length() < 2 || query.length() > 80) return List.of();
        List<ShopProduct> out = new ArrayList<>();
        for (ProductRow r : repo.products(storeId, query, null, true, Math.max(1, Math.min(limit, 10)), 0)) {
            String name = repo.translations(storeId, r.id()).stream().filter(t -> t.lang().equals(lang)).map(TranslationRow::name).findFirst().orElse(r.name());
            out.add(new ShopProduct(r.id(), name, UnitType.valueOf(r.unitType()), r.sellingPrice(), r.priceUnitQty()));
        }
        return out;
    }

    public record ShopCategory(UUID id, String name) {}

    /** Active categories for the chat menu, in the shop's display order. */
    @Transactional(readOnly = true)
    public List<ShopCategory> shopCategories(UUID storeId) {
        return repo.categories(storeId).stream().filter(CatalogueRepository.CategoryRow::active).map(c -> new ShopCategory(c.id(), c.name())).toList();
    }

    /** One page of a category's SELLABLE products (active and with a tax class set; others would fail at checkout). Asks for one extra row so the caller knows if there is a next page. */
    @Transactional(readOnly = true)
    public List<ShopProduct> shopCategoryPage(UUID storeId, UUID categoryId, String lang, int offset, int limit) {
        List<ShopProduct> out = new ArrayList<>();
        for (ProductRow r : repo.products(storeId, null, categoryId, true, Math.max(1, Math.min(limit, 50)), Math.max(0, offset))) {
            if (r.taxClass() == null) continue;
            String name = repo.translations(storeId, r.id()).stream().filter(t -> t.lang().equals(lang)).map(TranslationRow::name).findFirst().orElse(r.name());
            out.add(new ShopProduct(r.id(), name, UnitType.valueOf(r.unitType()), r.sellingPrice(), r.priceUnitQty()));
        }
        return out;
    }

    /** Shop-facing details for specific products, in the given order; inactive or unknown ids are dropped. */
    @Transactional(readOnly = true)
    public List<ShopProduct> shopProducts(UUID storeId, List<UUID> ids, String lang) {
        List<ShopProduct> out = new ArrayList<>();
        for (UUID id : ids) {
            repo.product(storeId, id).filter(ProductRow::active).ifPresent(r -> {
                String name = repo.translations(storeId, r.id()).stream().filter(t -> t.lang().equals(lang)).map(TranslationRow::name).findFirst().orElse(r.name());
                out.add(new ShopProduct(r.id(), name, UnitType.valueOf(r.unitType()), r.sellingPrice(), r.priceUnitQty()));
            });
        }
        return out;
    }

    /** All product ids of a store (search re-indexing). */
    @Transactional(readOnly = true)
    public List<UUID> allProductIds(UUID storeId) { return repo.products(storeId, null, null, null, 100000, 0).stream().map(ProductRow::id).toList(); }

    /** Server-side price/tax source of truth for pricing and checkout snapshots. */
    @Transactional(readOnly = true)
    public java.util.Optional<ProductRow> pricingRow(UUID storeId, UUID productId) { return repo.product(storeId, productId); }

    // ------------------------------------------------------------ helpers
    private ProductView view(AdminPrincipal p, ProductRow r, boolean detail) {
        boolean canSeeCost = p.permissions().contains("PRODUCT_MANAGE") || p.permissions().contains("FINANCE_VIEW");
        UnitType t = UnitType.valueOf(r.unitType());
        return new ProductView(r.id(), r.sku(), r.categoryId(), r.name(), r.description(), r.unitType(), t.baseUnit(), r.priceUnitQty(),
                r.sellingPrice(), canSeeCost ? r.costPrice() : null, r.taxClass(), r.gstRate(), r.hsnCode(), r.active(), r.priceUpdatedAt(),
                !"UNCONFIGURED".equals(r.taxClass()),
                detail ? repo.translations(p.storeId(), r.id()) : null, detail ? repo.aliases(p.storeId(), r.id()) : null);
    }

    private void requireCategory(AdminPrincipal p, UUID categoryId) {
        if (!repo.categoryExists(p.storeId(), categoryId)) throw ApiException.badRequest("UNKNOWN_CATEGORY", "Category not found");
    }

    private record Tax(String cls, BigDecimal rate) {}

    private static Tax tax(String taxClass, BigDecimal gst) {
        String c = taxClass == null ? "UNCONFIGURED" : taxClass;
        switch (c) {
            case "TAXABLE" -> {
                if (gst == null || gst.signum() <= 0 || gst.compareTo(new BigDecimal("100")) > 0 || gst.scale() > 2)
                    throw ApiException.badRequest("INVALID_GST", "TAXABLE products need a GST rate above 0 and up to 100 with at most 2 decimals");
                return new Tax(c, gst);
            }
            case "EXEMPT", "UNCONFIGURED" -> {
                if (gst != null) throw ApiException.badRequest("INVALID_GST", "GST rate is only allowed for TAXABLE products");
                return new Tax(c, null);
            }
            default -> throw ApiException.badRequest("INVALID_TAX_CLASS", "taxClass must be EXEMPT, TAXABLE or UNCONFIGURED");
        }
    }

    static BigDecimal money(BigDecimal v, String field) {
        if (v == null) throw ApiException.badRequest("PRICE_REQUIRED", field + " is required");
        if (v.signum() < 0 || v.stripTrailingZeros().scale() > 2 || v.compareTo(MAX_PRICE) > 0)
            throw ApiException.badRequest("INVALID_PRICE", field + " must be between 0 and 1,000,000 with at most 2 decimals");
        return v.setScale(2, RoundingMode.UNNECESSARY);
    }

    private static BigDecimal scale(BigDecimal v) { return v == null ? null : v.setScale(2, RoundingMode.HALF_UP); }
    private static String blankToNull(String s) { return s == null || s.isBlank() ? null : s.trim(); }
}
