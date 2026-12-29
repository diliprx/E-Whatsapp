package com.freshmart.search;

import com.freshmart.store.StoreContext;
import com.freshmart.store.StoreService;
import com.freshmart.support.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.*;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Measured search quality on a small golden set (typos, spelling variants, Tamil script, staff aliases, unrelated queries).
 * This is a regression guard for the local embedder + text matching, not a claim about real-world accuracy: grow the set with real customer
 * misses (search_misses) before relying on it.
 */
class SearchQualityIT extends IntegrationTest {
    @Autowired TestUsers users;
    @Autowired StoreService stores;
    @Autowired SearchService search;
    @Autowired com.freshmart.security.TotpService totp;

    private static final String[] NAMES = {"Tomato", "Onion", "Potato", "Basmati Rice", "Toor Dal", "Sugar", "Salt", "Wheat Flour", "Coconut Oil", "Milk", "Banana",
            "Green Chilli", "Coriander Leaves", "Turmeric Powder", "Tea Powder"};
    private static Map<String, UUID> ids;

    @BeforeEach void seed() throws Exception {
        if (ids != null) return;
        var api = new Api(mvc, clock, totp);
        String manager = api.fullLogin(users.create("MANAGER", true));
        UUID cat = UUID.fromString(Api.json(api.post("/api/v1/admin/catalogue/categories", manager, "{\"slug\":\"q-" + System.nanoTime() + "\",\"name\":\"Quality\"}").andReturn(), "$.id"));
        Map<String, UUID> m = new LinkedHashMap<>();
        for (String n : NAMES)
            m.put(n, UUID.fromString(Api.json(api.post("/api/v1/admin/catalogue/products", manager, "{\"sku\":\"Q-" + UUID.randomUUID().toString().substring(0, 12) + "\",\"categoryId\":\"" + cat + "\",\"name\":\"" + n
                    + "\",\"unitType\":\"COUNT\",\"price\":10.00,\"taxClass\":\"EXEMPT\"}").andExpect(status().isCreated()).andReturn(), "$.id")));
        String[][] tamil = {{"Tomato", "தக்காளி"}, {"Onion", "வெங்காயம்"}, {"Potato", "உருளைக்கிழங்கு"}, {"Banana", "வாழைப்பழம்"}};
        for (String[] t : tamil) api.put("/api/v1/admin/catalogue/products/" + m.get(t[0]) + "/translations/ta", manager, "{\"name\":\"" + t[1] + "\",\"reviewedByHuman\":true}").andExpect(status().isOk());
        String[][] aliases = {{"Tomato", "thakkali"}, {"Onion", "vengayam"}, {"Toor Dal", "tuvaram paruppu"}, {"Potato", "urulai kizhangu"}};
        for (String[] a : aliases) api.post("/api/v1/admin/catalogue/products/" + m.get(a[0]) + "/aliases", manager, "{\"alias\":\"" + a[1] + "\",\"lang\":\"ta\"}").andExpect(status().isCreated());
        ids = m;
    }

    /** Ranking among THIS test's products only (the database is shared with other tests that may own look-alike names). */
    private List<UUID> top(String q, int n) {
        var store = stores.defaultStore().id();
        Set<UUID> mine = new HashSet<>(ids.values());
        return StoreContext.callAs(store, () -> search.rankAll(store, q).stream().map(SearchService.Hit::productId).filter(mine::contains).limit(n).toList());
    }

    private boolean anyHit(String q) { var store = stores.defaultStore().id(); return !StoreContext.callAs(store, () -> search.rankAll(store, q)).isEmpty(); }

    @Test void typosVariantsScriptsAndAliasesAreFoundInTheTopThree() {
        String[][] golden = {
                {"tomatoo", "Tomato"}, {"tomto", "Tomato"}, {"onoin", "Onion"}, {"potatoe", "Potato"}, {"basmathi rice", "Basmati Rice"}, {"toor daal", "Toor Dal"},
                {"suger", "Sugar"}, {"wheat flor", "Wheat Flour"}, {"cocnut oil", "Coconut Oil"}, {"banan", "Banana"}, {"green chili", "Green Chilli"},
                {"corriander", "Coriander Leaves"}, {"tumeric powder", "Turmeric Powder"}, {"tea powdr", "Tea Powder"},
                {"தக்காளி", "Tomato"}, {"தக்காலி", "Tomato"}, {"வெங்காயம்", "Onion"}, {"வெங்காயாம்", "Onion"},
                {"thakkali", "Tomato"}, {"vengayam", "Onion"}, {"vengayamm", "Onion"}, {"tuvaram paruppu", "Toor Dal"}, {"urulai kizhangu", "Potato"}};
        List<String> misses = new ArrayList<>();
        int hit = 0;
        for (String[] g : golden) {
            if (top(g[0], 3).contains(ids.get(g[1]))) hit++; else misses.add(g[0] + " -> " + g[1]);
        }
        double recall = hit / (double) golden.length;
        System.out.printf("search quality: recall@3 = %.2f (%d/%d); missed: %s%n", recall, hit, golden.length, misses);
        assertThat(recall).as("recall@3, missed: " + misses).isGreaterThanOrEqualTo(0.90);
    }

    @Test void cleanAndAliasQueriesPutTheRightProductFirst() {
        for (String[] g : new String[][]{{"tomato", "Tomato"}, {"basmati rice", "Basmati Rice"}, {"thakkali", "Tomato"}, {"தக்காளி", "Tomato"}, {"milk", "Milk"}, {"sugar", "Sugar"}})
            assertThat(top(g[0], 3).get(0)).as(g[0]).isEqualTo(ids.get(g[1]));
    }

    @Test void unrelatedQueriesReturnNothingInsteadOfGuessing() {
        List<String> falsePositives = new ArrayList<>();
        for (String q : new String[]{"laptop charger", "bluetooth speaker", "zzzz qqqq", "hello how are you", "cement bag", "mobile recharge", "பேருந்து சீட்டு"})
            if (anyHit(q)) falsePositives.add(q);
        System.out.println("search quality: false positives = " + falsePositives);
        assertThat(falsePositives).isEmpty();
    }
}
