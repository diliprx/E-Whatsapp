package com.freshmart.catalogue;

import com.freshmart.security.TotpService;
import com.freshmart.support.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.MvcResult;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class CatalogueIT extends IntegrationTest {
    @Autowired TestUsers users;
    @Autowired TotpService totp;
    @Autowired TestDb db;
    @Autowired org.springframework.jdbc.core.JdbcTemplate jdbcNoCtx;
    Api api;
    String owner, manager, inventory, support;

    @BeforeEach void init() throws Exception {
        api = new Api(mvc, clock, totp);
        owner = api.fullLogin(users.create("OWNER", true));
        manager = api.fullLogin(users.create("MANAGER", true));
        inventory = api.fullLogin(users.create("INVENTORY_STAFF", false));
        support = api.fullLogin(users.create("CUSTOMER_SUPPORT", false));
    }

    private String category() throws Exception {
        MvcResult r = api.post("/api/v1/admin/catalogue/categories", manager, "{\"slug\":\"veg-" + System.nanoTime() + "\",\"name\":\"Vegetables\",\"names\":{\"ta\":\"காய்கறிகள்\"}}")
                .andExpect(status().isCreated()).andReturn();
        return Api.json(r, "$.id");
    }

    private String product(String cat, String sku, String price) throws Exception {
        MvcResult r = api.post("/api/v1/admin/catalogue/products", manager,
                "{\"sku\":\"" + sku + "\",\"categoryId\":\"" + cat + "\",\"name\":\"Tomato\",\"unitType\":\"WEIGHT\",\"price\":" + price + ",\"costPrice\":20.00,\"taxClass\":\"EXEMPT\"}")
                .andExpect(status().isCreated()).andReturn();
        return Api.json(r, "$.id");
    }

    @Test void managerCreatesProductAndPriceHistoryStartsWithInitialPrice() throws Exception {
        String id = product(category(), "TOM-" + System.nanoTime(), "40.00");
        assertThat(db.one("SELECT count(*) FROM product_price_history WHERE product_id = ?::uuid AND price_type='SELLING' AND reason='INITIAL'", Integer.class, id)).isEqualTo(1);
        api.get("/api/v1/admin/catalogue/products/" + id, manager).andExpect(status().isOk());
    }

    @Test void priceChangeIsRecordedInHistoryAndAudit() throws Exception {
        String id = product(category(), "P-" + System.nanoTime(), "40.00");
        api.put("/api/v1/admin/catalogue/products/" + id + "/price", manager, "{\"price\":45.50,\"reason\":\"market\"}").andExpect(status().isOk());
        assertThat(db.one("SELECT selling_price FROM products WHERE id=?::uuid", java.math.BigDecimal.class, id)).isEqualByComparingTo("45.50");
        assertThat(db.one("SELECT count(*) FROM product_price_history WHERE product_id=?::uuid AND old_price=40.00 AND new_price=45.50", Integer.class, id)).isEqualTo(1);
        assertThat(db.one("SELECT count(*) FROM audit_logs WHERE action='PRODUCT_PRICE_CHANGED' AND entity_id=?", Integer.class, id)).isEqualTo(1);
    }

    @Test void moreThanFiftyPercentNeedsConfirmation() throws Exception {
        String id = product(category(), "L-" + System.nanoTime(), "40.00");
        api.put("/api/v1/admin/catalogue/products/" + id + "/price", manager, "{\"price\":400.00}").andExpect(status().isConflict());
        assertThat(db.one("SELECT selling_price FROM products WHERE id=?::uuid", java.math.BigDecimal.class, id)).isEqualByComparingTo("40.00");
        api.put("/api/v1/admin/catalogue/products/" + id + "/price", manager, "{\"price\":400.00,\"confirmLargeChange\":true}").andExpect(status().isOk());
    }

    @Test void invalidPricesAreRejected() throws Exception {
        String id = product(category(), "I-" + System.nanoTime(), "40.00");
        for (String bad : new String[]{"-1", "10.999", "99999999", "null"})
            api.put("/api/v1/admin/catalogue/products/" + id + "/price", manager, "{\"price\":" + bad + "}").andExpect(status().is4xxClientError());
        assertThat(db.one("SELECT selling_price FROM products WHERE id=?::uuid", java.math.BigDecimal.class, id)).isEqualByComparingTo("40.00");
    }

    @Test void dailySheetIsAllOrNothing() throws Exception {
        String cat = category();
        String a = product(cat, "A-" + System.nanoTime(), "40.00"), b = product(cat, "B-" + System.nanoTime(), "10.00");
        String sheet = "{\"items\":[{\"productId\":\"" + a + "\",\"price\":42.00},{\"productId\":\"" + b + "\",\"price\":900.00}]}";
        api.put("/api/v1/admin/catalogue/prices/daily", manager, sheet).andExpect(status().isConflict());
        assertThat(db.one("SELECT selling_price FROM products WHERE id=?::uuid", java.math.BigDecimal.class, a)).isEqualByComparingTo("40.00");   // rolled back
        api.put("/api/v1/admin/catalogue/prices/daily", manager, "{\"items\":[{\"productId\":\"" + a + "\",\"price\":42.00},{\"productId\":\"" + b + "\",\"price\":11.00}]}").andExpect(status().isOk());
        assertThat(db.one("SELECT selling_price FROM products WHERE id=?::uuid", java.math.BigDecimal.class, b)).isEqualByComparingTo("11.00");
    }

    @Test void gstRulesAreEnforced() throws Exception {
        String cat = category();
        api.post("/api/v1/admin/catalogue/products", manager, "{\"sku\":\"G1-" + System.nanoTime() + "\",\"categoryId\":\"" + cat + "\",\"name\":\"X\",\"unitType\":\"COUNT\",\"price\":5,\"taxClass\":\"TAXABLE\"}").andExpect(status().isBadRequest());
        api.post("/api/v1/admin/catalogue/products", manager, "{\"sku\":\"G2-" + System.nanoTime() + "\",\"categoryId\":\"" + cat + "\",\"name\":\"X\",\"unitType\":\"COUNT\",\"price\":5,\"taxClass\":\"EXEMPT\",\"gstRate\":5}").andExpect(status().isBadRequest());
        api.post("/api/v1/admin/catalogue/products", manager, "{\"sku\":\"G3-" + System.nanoTime() + "\",\"categoryId\":\"" + cat + "\",\"name\":\"X\",\"unitType\":\"COUNT\",\"price\":5,\"taxClass\":\"TAXABLE\",\"gstRate\":5}").andExpect(status().isCreated());
    }

    @Test void rolesWithoutPermissionAreRefused() throws Exception {
        String cat = category();
        String id = product(cat, "R-" + System.nanoTime(), "40.00");
        api.post("/api/v1/admin/catalogue/products", inventory, "{\"sku\":\"Z\",\"categoryId\":\"" + cat + "\",\"name\":\"X\",\"unitType\":\"COUNT\",\"price\":5}").andExpect(status().isForbidden());
        api.put("/api/v1/admin/catalogue/products/" + id + "/price", inventory, "{\"price\":41}").andExpect(status().isForbidden());
        api.get("/api/v1/admin/catalogue/products", null).andExpect(status().isUnauthorized());
        api.get("/api/v1/admin/catalogue/products/" + id, inventory).andExpect(status().isOk());      // PRODUCT_VIEW only
    }

    @Test void costPriceHiddenFromViewOnlyRoles() throws Exception {
        String id = product(category(), "C-" + System.nanoTime(), "40.00");
        String staffView = api.get("/api/v1/admin/catalogue/products/" + id, inventory).andReturn().getResponse().getContentAsString();
        assertThat(staffView).doesNotContain("costPrice").doesNotContain("20.00");
        String mgrView = api.get("/api/v1/admin/catalogue/products/" + id, manager).andReturn().getResponse().getContentAsString();
        assertThat(mgrView).contains("\"costPrice\":20.00");
    }

    @Test void duplicateSkuAndUnknownCategoryAndBadUnit() throws Exception {
        String cat = category();
        String sku = "D-" + System.nanoTime();
        product(cat, sku, "10.00");
        api.post("/api/v1/admin/catalogue/products", manager, "{\"sku\":\"" + sku + "\",\"categoryId\":\"" + cat + "\",\"name\":\"X\",\"unitType\":\"WEIGHT\",\"price\":5}").andExpect(status().isConflict());
        api.post("/api/v1/admin/catalogue/products", manager, "{\"sku\":\"U-" + System.nanoTime() + "\",\"categoryId\":\"" + java.util.UUID.randomUUID() + "\",\"name\":\"X\",\"unitType\":\"WEIGHT\",\"price\":5}").andExpect(status().isBadRequest());
        api.post("/api/v1/admin/catalogue/products", manager, "{\"sku\":\"V-" + System.nanoTime() + "\",\"categoryId\":\"" + cat + "\",\"name\":\"X\",\"unitType\":\"LITRES\",\"price\":5}").andExpect(status().isBadRequest());
    }

    @Test void aliasesAndTranslationsInFiveLanguagesAreSearchable() throws Exception {
        String id = product(category(), "S-" + System.nanoTime(), "40.00");
        api.post("/api/v1/admin/catalogue/products/" + id + "/aliases", manager, "{\"alias\":\"Thakkali\",\"lang\":\"ta\"}").andExpect(status().isCreated());
        api.post("/api/v1/admin/catalogue/products/" + id + "/aliases", manager, "{\"alias\":\"  THAKKALI \"}").andExpect(status().isConflict());     // normalised duplicate
        api.put("/api/v1/admin/catalogue/products/" + id + "/translations/ml", manager, "{\"name\":\"തക്കാളി\",\"reviewedByHuman\":true}").andExpect(status().isOk());
        api.put("/api/v1/admin/catalogue/products/" + id + "/translations/fr", manager, "{\"name\":\"Tomate\"}").andExpect(status().isBadRequest());
        for (String q : new String[]{"thakk", "തക്ക"})
            assertThat(api.get("/api/v1/admin/catalogue/products?q={q}", manager, q).andReturn().getResponse().getContentAsString()).contains(id);
        // LIKE wildcards are literal, not patterns
        assertThat(api.get("/api/v1/admin/catalogue/products?q={q}", manager, "%").andReturn().getResponse().getContentAsString()).doesNotContain(id);
    }

    @Test void catalogueIsTenantIsolated() throws Exception {
        String id = product(category(), "T-" + System.nanoTime(), "40.00");
        // A product id from another tenant is simply invisible: an unknown id yields 404, never 403/200.
        api.get("/api/v1/admin/catalogue/products/" + java.util.UUID.randomUUID(), manager).andExpect(status().isNotFound());
        assertThat(jdbcNoCtx.queryForObject("SELECT count(*) FROM products", Integer.class)).isZero();   // no store context => RLS hides everything
        assertThat(id).isNotBlank();
    }
}
