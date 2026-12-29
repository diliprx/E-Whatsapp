package com.freshmart.catalogue;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.*;

/** Explicit SQL: every statement filters by store_id AND runs under RLS (defence in depth). */
@Repository
public class CatalogueRepository {
    public record CategoryRow(UUID id, String slug, String name, String nameI18n, int sortOrder, boolean active) {}
    public record ProductRow(UUID id, String sku, UUID categoryId, String name, String description, String unitType,
                             BigDecimal priceUnitQty, BigDecimal sellingPrice, BigDecimal costPrice, String taxClass,
                             BigDecimal gstRate, String hsnCode, boolean active, Instant priceUpdatedAt) {}
    public record TranslationRow(String lang, String name, String description, boolean reviewedByHuman) {}
    public record AliasRow(UUID id, String alias, String lang) {}

    private static final String PRODUCT_COLS = "id, sku, category_id, name, description, unit_type, price_unit_qty, selling_price, cost_price, " +
            "tax_class, gst_rate, hsn_code, active, price_updated_at";
    private final JdbcClient jdbc;

    public CatalogueRepository(JdbcClient jdbc) { this.jdbc = jdbc; }

    // ---- categories
    public List<CategoryRow> categories(UUID store) {
        return jdbc.sql("SELECT id, slug, name, name_i18n::text AS i18n, sort_order, active FROM categories WHERE store_id=:s ORDER BY sort_order, name")
                .param("s", store).query((rs, n) -> new CategoryRow((UUID) rs.getObject(1), rs.getString(2), rs.getString(3), rs.getString(4), rs.getInt(5), rs.getBoolean(6))).list();
    }

    public void insertCategory(UUID store, UUID id, String slug, String name, String i18nJson, int sort) {
        jdbc.sql("INSERT INTO categories(id, store_id, slug, name, name_i18n, sort_order) VALUES (:id,:s,:slug,:name,CAST(:i AS jsonb),:sort)")
                .param("id", id).param("s", store).param("slug", slug).param("name", name).param("i", i18nJson).param("sort", sort).update();
    }

    public int updateCategory(UUID store, UUID id, String name, String i18nJson, int sort, boolean active) {
        return jdbc.sql("UPDATE categories SET name=:name, name_i18n=CAST(:i AS jsonb), sort_order=:sort, active=:active, version=version+1 WHERE id=:id AND store_id=:s")
                .param("name", name).param("i", i18nJson).param("sort", sort).param("active", active).param("id", id).param("s", store).update();
    }

    public boolean categoryExists(UUID store, UUID id) {
        return jdbc.sql("SELECT count(*) FROM categories WHERE id=:id AND store_id=:s").param("id", id).param("s", store).query(Long.class).single() > 0;
    }

    // ---- products
    public void insertProduct(UUID store, UUID id, String sku, UUID category, String name, String description, UnitType type,
                              BigDecimal priceUnitQty, BigDecimal price, BigDecimal cost, String taxClass, BigDecimal gst, String hsn) {
        jdbc.sql("""
                INSERT INTO products(id, store_id, sku, category_id, name, description, unit_type, price_unit_qty, selling_price, cost_price, tax_class, gst_rate, hsn_code)
                VALUES (:id,:s,:sku,:cat,:name,:desc,:type,:puq,:price,:cost,:tax,:gst,:hsn)""")
                .param("id", id).param("s", store).param("sku", sku).param("cat", category).param("name", name).param("desc", description)
                .param("type", type.name()).param("puq", priceUnitQty).param("price", price).param("cost", cost).param("tax", taxClass)
                .param("gst", gst).param("hsn", hsn).update();
    }

    public Optional<ProductRow> product(UUID store, UUID id) {
        return jdbc.sql("SELECT " + PRODUCT_COLS + " FROM products WHERE id=:id AND store_id=:s").param("id", id).param("s", store).query(this::mapProduct).optional();
    }

    /** Row lock so concurrent price changes serialise and history always chains old -> new correctly. */
    public Optional<ProductRow> productForUpdate(UUID store, UUID id) {
        return jdbc.sql("SELECT " + PRODUCT_COLS + " FROM products WHERE id=:id AND store_id=:s FOR UPDATE").param("id", id).param("s", store).query(this::mapProduct).optional();
    }

    public List<ProductRow> products(UUID store, String q, UUID category, Boolean active, int limit, int offset) {
        return jdbc.sql("SELECT " + PRODUCT_COLS + """
                 \s FROM products p WHERE p.store_id=:s
                   AND (CAST(:cat AS uuid) IS NULL OR p.category_id=:cat)
                   AND (CAST(:active AS boolean) IS NULL OR p.active=:active)
                   AND (CAST(:q AS text) IS NULL OR lower(p.name) LIKE :qlike ESCAPE '\\' OR lower(p.sku) LIKE :qlike ESCAPE '\\'
                        OR EXISTS (SELECT 1 FROM product_aliases a WHERE a.product_id=p.id AND a.store_id=p.store_id AND a.alias_norm LIKE :qlike ESCAPE '\\')
                        OR EXISTS (SELECT 1 FROM product_translations t WHERE t.product_id=p.id AND t.store_id=p.store_id AND lower(t.name) LIKE :qlike ESCAPE '\\'))
                 ORDER BY p.name, p.id LIMIT :lim OFFSET :off""")
                .param("s", store).param("cat", category).param("active", active).param("q", q)
                .param("qlike", q == null ? null : "%" + TextNormalizer.likeLiteral(q.toLowerCase(Locale.ROOT)) + "%")
                .param("lim", limit).param("off", offset).query(this::mapProduct).list();
    }

    public int updateProduct(UUID store, UUID id, UUID category, String name, String description, BigDecimal cost, String taxClass, BigDecimal gst, String hsn, boolean active) {
        return jdbc.sql("""
                UPDATE products SET category_id=:cat, name=:name, description=:desc, cost_price=:cost, tax_class=:tax, gst_rate=:gst,
                       hsn_code=:hsn, active=:active, version=version+1 WHERE id=:id AND store_id=:s""")
                .param("cat", category).param("name", name).param("desc", description).param("cost", cost).param("tax", taxClass)
                .param("gst", gst).param("hsn", hsn).param("active", active).param("id", id).param("s", store).update();
    }

    public void updateSellingPrice(UUID store, UUID id, BigDecimal price, Instant now) {
        jdbc.sql("UPDATE products SET selling_price=:p, price_updated_at=:now, version=version+1 WHERE id=:id AND store_id=:s")
                .param("p", price).param("now", Timestamp.from(now)).param("id", id).param("s", store).update();
    }

    public void insertPriceHistory(UUID store, UUID product, String type, BigDecimal oldPrice, BigDecimal newPrice, String reason, UUID by, Instant at) {
        jdbc.sql("INSERT INTO product_price_history(id, store_id, product_id, price_type, old_price, new_price, reason, changed_by, changed_at) VALUES (:id,:s,:p,:t,:o,:n,:r,:by,:at)")
                .param("id", UUID.randomUUID()).param("s", store).param("p", product).param("t", type).param("o", oldPrice).param("n", newPrice)
                .param("r", reason).param("by", by).param("at", Timestamp.from(at)).update();
    }

    public List<Map<String, Object>> priceHistory(UUID store, UUID product, int limit) {
        return jdbc.sql("SELECT price_type, old_price, new_price, reason, changed_by, changed_at FROM product_price_history WHERE store_id=:s AND product_id=:p ORDER BY changed_at DESC, id LIMIT :l")
                .param("s", store).param("p", product).param("l", limit).query().listOfRows();
    }

    // ---- translations / aliases
    public void upsertTranslation(UUID store, UUID product, String lang, String name, String description, boolean reviewed, UUID by, Instant at) {
        jdbc.sql("""
                INSERT INTO product_translations(product_id, lang, store_id, name, description, reviewed_by_human, reviewed_by, reviewed_at)
                VALUES (:p,:l,:s,:n,:d,:rev,:by,:at)
                ON CONFLICT (product_id, lang) DO UPDATE SET name=EXCLUDED.name, description=EXCLUDED.description,
                  reviewed_by_human=EXCLUDED.reviewed_by_human, reviewed_by=EXCLUDED.reviewed_by, reviewed_at=EXCLUDED.reviewed_at, updated_at=now()""")
                .param("p", product).param("l", lang).param("s", store).param("n", name).param("d", description).param("rev", reviewed)
                .param("by", reviewed ? by : null).param("at", reviewed ? Timestamp.from(at) : null).update();
    }

    public List<TranslationRow> translations(UUID store, UUID product) {
        return jdbc.sql("SELECT lang, name, description, reviewed_by_human FROM product_translations WHERE store_id=:s AND product_id=:p ORDER BY lang")
                .param("s", store).param("p", product).query((rs, n) -> new TranslationRow(rs.getString(1), rs.getString(2), rs.getString(3), rs.getBoolean(4))).list();
    }

    public void insertAlias(UUID store, UUID product, UUID id, String alias, String norm, String lang, UUID by) {
        jdbc.sql("INSERT INTO product_aliases(id, store_id, product_id, alias, alias_norm, lang, created_by) VALUES (:id,:s,:p,:a,:n,:l,:by)")
                .param("id", id).param("s", store).param("p", product).param("a", alias).param("n", norm).param("l", lang).param("by", by).update();
    }

    public int deleteAlias(UUID store, UUID product, UUID aliasId) {
        return jdbc.sql("DELETE FROM product_aliases WHERE id=:id AND product_id=:p AND store_id=:s").param("id", aliasId).param("p", product).param("s", store).update();
    }

    public List<AliasRow> aliases(UUID store, UUID product) {
        return jdbc.sql("SELECT id, alias, lang FROM product_aliases WHERE store_id=:s AND product_id=:p ORDER BY alias_norm")
                .param("s", store).param("p", product).query((rs, n) -> new AliasRow((UUID) rs.getObject(1), rs.getString(2), rs.getString(3))).list();
    }

    private ProductRow mapProduct(java.sql.ResultSet rs, int n) throws java.sql.SQLException {
        return new ProductRow((UUID) rs.getObject("id"), rs.getString("sku"), (UUID) rs.getObject("category_id"), rs.getString("name"),
                rs.getString("description"), rs.getString("unit_type"), rs.getBigDecimal("price_unit_qty"), rs.getBigDecimal("selling_price"),
                rs.getBigDecimal("cost_price"), rs.getString("tax_class"), rs.getBigDecimal("gst_rate"), rs.getString("hsn_code"),
                rs.getBoolean("active"), rs.getTimestamp("price_updated_at").toInstant());
    }
}
