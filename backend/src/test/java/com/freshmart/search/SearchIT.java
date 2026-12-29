package com.freshmart.search;

import com.freshmart.ai.Advisor;
import com.freshmart.ai.Suggestion;
import com.freshmart.customer.CustomerService;
import com.freshmart.common.Hashing;
import com.freshmart.store.StoreContext;
import com.freshmart.store.StoreService;
import com.freshmart.support.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;

import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.Callable;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class SearchIT extends IntegrationTest {
    @Autowired TestUsers users;
    @Autowired TestDb db;
    @Autowired StoreService stores;
    @Autowired SearchService search;
    @Autowired com.freshmart.whatsapp.ConversationService conversations;
    @Autowired CustomerService customers;
    @Autowired com.freshmart.security.TotpService totp;
    Api api;
    String manager, orderStaff, inventory;
    UUID store, category;

    @BeforeEach void init() throws Exception {
        api = new Api(mvc, clock, totp);
        manager = api.fullLogin(users.create("MANAGER", true));
        orderStaff = api.fullLogin(users.create("ORDER_STAFF", false));
        inventory = api.fullLogin(users.create("INVENTORY_STAFF", false));
        store = stores.defaultStore().id();
        category = UUID.fromString(Api.json(api.post("/api/v1/admin/catalogue/categories", manager, "{\"slug\":\"se-" + System.nanoTime() + "\",\"name\":\"C\"}").andReturn(), "$.id"));
    }

    private <T> T in(Callable<T> c) { return StoreContext.callAs(store, c); }
    private static String token() { return "zq" + Long.toString(System.nanoTime(), 36); }

    private UUID product(String name) throws Exception {
        UUID id = UUID.fromString(Api.json(api.post("/api/v1/admin/catalogue/products", manager, "{\"sku\":\"SE-" + System.nanoTime() + "\",\"categoryId\":\"" + category + "\",\"name\":\"" + name
                + "\",\"unitType\":\"COUNT\",\"price\":25.00,\"taxClass\":\"EXEMPT\"}").andExpect(status().isCreated()).andReturn(), "$.id"));
        api.post("/api/v1/admin/inventory/" + id + "/adjust", inventory, "{\"kind\":\"OPENING\",\"quantity\":50,\"unit\":\"piece\",\"reason\":\"open\"}").andExpect(status().isOk());
        return id;
    }

    private List<SearchService.Hit> find(String q) { return in(() -> search.search(store, q, 5)); }
    private boolean finds(String q, UUID id) { return find(q).stream().anyMatch(h -> h.productId().equals(id)); }

    // ---------------------------------------------------------------- index + search
    @Test void newProductsAreIndexedAutomaticallyAndTyposStillFindThem() throws Exception {
        String t = token();
        UUID id = product(t + " tomato");
        assertThat(db.one("SELECT count(*) FROM product_search_docs WHERE product_id=?", Integer.class, id)).isEqualTo(1);
        var exact = find(t + " tomato");
        assertThat(exact.get(0).productId()).isEqualTo(id);
        assertThat(exact.get(0).confidence()).isEqualTo(SearchService.Confidence.EXACT);
        assertThat(finds(t + " tomatoo", id)).isTrue();                       // typo
        assertThat(finds(t + " tomto", id)).isTrue();                         // dropped letter
        assertThat(find("completely unrelated words xyz")).isEmpty();
    }

    @Test void aliasesAndTranslationsAreSearchableAndRemovalIsReflected() throws Exception {
        String t = token();
        UUID id = product(t + " brinjal");
        api.post("/api/v1/admin/catalogue/products/" + id + "/aliases", manager, "{\"alias\":\"" + t + " kathirikai\",\"lang\":\"ta\"}").andExpect(status().isCreated());
        var hit = find(t + " kathirikai");
        assertThat(hit.get(0).productId()).isEqualTo(id);
        assertThat(hit.get(0).confidence()).isEqualTo(SearchService.Confidence.EXACT);
        api.put("/api/v1/admin/catalogue/products/" + id + "/translations/ta", manager, "{\"name\":\"" + t + " கத்தரிக்காய்\",\"reviewedByHuman\":true}").andExpect(status().isOk());
        assertThat(find(t + " கத்தரிக்காய்").get(0).productId()).isEqualTo(id);
        assertThat(finds(t + " கத்தரிகாய்", id)).isTrue();                    // spelling variant in Tamil script

        String aliasId = db.one("SELECT id::text FROM product_aliases WHERE product_id=?", String.class, id);
        api.delete("/api/v1/admin/catalogue/products/" + id + "/aliases/" + aliasId, manager).andExpect(status().isNoContent());
        assertThat(find(t + " kathirikai").stream().filter(h -> h.productId().equals(id) && h.confidence() == SearchService.Confidence.EXACT)).isEmpty();
    }

    @Test void inactiveProductsNeverAppear() throws Exception {
        String t = token();
        UUID id = product(t + " mango");
        assertThat(finds(t + " mango", id)).isTrue();
        UUID cat = category;
        api.put("/api/v1/admin/catalogue/products/" + id, manager, "{\"categoryId\":\"" + cat + "\",\"name\":\"" + t + " mango\",\"taxClass\":\"EXEMPT\",\"active\":false}").andExpect(status().isOk());
        assertThat(finds(t + " mango", id)).isFalse();
    }

    @Test void renamingAProductUpdatesTheIndex() throws Exception {
        String t = token();
        UUID id = product(t + " apple");
        api.put("/api/v1/admin/catalogue/products/" + id, manager, "{\"categoryId\":\"" + category + "\",\"name\":\"" + t + " guava\",\"taxClass\":\"EXEMPT\",\"active\":true}").andExpect(status().isOk());
        assertThat(db.one("SELECT name FROM products WHERE id=?", String.class, id)).isEqualTo(t + " guava");
        assertThat(finds(t + " guavaa", id)).isTrue();
    }

    @Test void searchIsExactFirstAndReturnsAtMostTheRequestedNumber() throws Exception {
        String t = token();
        UUID a = product(t + " sugar");
        for (int i = 0; i < 4; i++) product(t + " sugar" + i);
        var hits = find(t + " sugar");
        assertThat(hits.get(0).productId()).isEqualTo(a);
        assertThat(in(() -> search.search(store, t + " sugar", 2))).hasSize(2);
    }

    @Test void reindexRebuildsEverythingAndIsRestrictedToCatalogueManagers() throws Exception {
        String t = token();
        UUID id = product(t + " onion");
        db.update("DELETE FROM product_search_docs WHERE product_id = ?", id);
        assertThat(finds(t + " onion", id)).isTrue();                          // text match does not need the vector index
        api.post("/api/v1/admin/search/reindex", orderStaff, "{}").andExpect(status().isForbidden());
        api.post("/api/v1/admin/search/reindex", null, "{}").andExpect(status().isUnauthorized());
        api.post("/api/v1/admin/search/reindex", manager, "{}").andExpect(status().isOk());
        assertThat(db.one("SELECT count(*) FROM product_search_docs WHERE product_id=?", Integer.class, id)).isEqualTo(1);
    }

    @Test void staffPreviewEndpointWorksAndValidatesInput() throws Exception {
        String t = token();
        UUID id = product(t + " carrot");
        api.get("/api/v1/admin/search?q=" + t + "%20carot", manager).andExpect(status().isOk()).andExpect(content().string(org.hamcrest.Matchers.containsString(id.toString())));
        api.get("/api/v1/admin/search?q=" + "x".repeat(81), manager).andExpect(status().isBadRequest());
        api.get("/api/v1/admin/search?q=rice", null).andExpect(status().isUnauthorized());
    }

    // ---------------------------------------------------------------- misses
    @Test void missesAreCountedWithoutPersonalDataAndManageable() throws Exception {
        String q = "zzmissing" + Long.toString(System.nanoTime(), 36).replaceAll("[0-9]", "x");
        in(() -> { search.recordMiss(store, q); search.recordMiss(store, q.toUpperCase()); search.recordMiss(store, "call 9876543210 now"); search.recordMiss(store, "me@example.com"); return null; });
        var list = in(() -> search.misses(store, false, 200));
        var mine = list.stream().filter(m -> m.query().equals(q)).findFirst().orElseThrow();
        assertThat(mine.hits()).isEqualTo(2);
        assertThat(list).noneMatch(m -> m.query().contains("9876543210") || m.query().contains("example"));
        api.get("/api/v1/admin/search/misses", orderStaff).andExpect(status().isForbidden());
        api.get("/api/v1/admin/search/misses", manager).andExpect(status().isOk()).andExpect(content().string(org.hamcrest.Matchers.containsString(q)));
        api.post("/api/v1/admin/search/misses/" + mine.id() + "/resolve", manager, "{}").andExpect(status().isNoContent());
        assertThat(in(() -> search.misses(store, false, 200)).stream().anyMatch(m -> m.query().equals(q))).isFalse();
        api.post("/api/v1/admin/search/misses/" + UUID.randomUUID() + "/resolve", manager, "{}").andExpect(status().isNotFound());
    }

    // ---------------------------------------------------------------- chat integration
    private String wa;
    private String phone;

    private void say(String text) throws Exception {
        String wamid = "wamid.IN" + UUID.randomUUID().toString().replace("-", "");
        String body = "{\"object\":\"whatsapp_business_account\",\"entry\":[{\"changes\":[{\"value\":{\"contacts\":[{\"profile\":{\"name\":\"T\"}}],\"messages\":[{\"from\":\"" + wa + "\",\"id\":\"" + wamid
                + "\",\"type\":\"text\",\"text\":{\"body\":\"" + text.replace("\"", "\\\"") + "\"}}]}}]}]}";
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        mvc.perform(MockMvcRequestBuilders.post("/webhooks/whatsapp").contentType(MediaType.APPLICATION_JSON).content(bytes)
                .header("X-Hub-Signature-256", "sha256=" + Hashing.hmacSha256Hex(WA_APP_SECRET.getBytes(StandardCharsets.UTF_8), bytes))).andExpect(status().isOk());
    }

    private UUID customerId() { return in(() -> customers.findOrCreate(phone, "x", "en")); }
    private String lastReply() {
        UUID conv = db.one("SELECT id FROM whatsapp_conversations WHERE customer_id=?", UUID.class, customerId());
        var outs = in(() -> conversations.messages(conv, 100)).stream().filter(m -> m.direction().equals("OUT")).toList();
        return outs.get(outs.size() - 1).text();
    }

    @Test void aMisspeltItemInChatGetsSuggestionsAndNothingIsAddedUntilTheCustomerChooses() throws Exception {
        phone = "9" + String.format("%09d", Math.abs(System.nanoTime()) % 1_000_000_000L);
        wa = "91" + phone;
        String t = token();
        UUID id = product(t + " tomato");
        say(t + " tomatoo");                                                   // not an exact/substring match, so the exact search finds nothing
        String r = lastReply();
        assertThat(r).contains("Did you mean").contains("1. " + t + " tomato").contains("Rs 25.00");
        say("cart");
        assertThat(lastReply()).contains("empty");                             // a suggestion is never auto-added
        say("1");
        assertThat(lastReply()).contains("How much");
        say("2");
        assertThat(lastReply()).contains("Added 2 piece");
        say("cart");
        assertThat(lastReply()).contains("= Rs 50.00");                        // price came from the server, not from the text
        assertThat(db.one("SELECT count(*) FROM cart_items ci JOIN carts c ON c.id=ci.cart_id WHERE c.customer_id=? AND ci.product_id=?", Integer.class, customerId(), id)).isEqualTo(1);
    }

    @Test void unmatchedChatQueriesBecomeMissesForStaff() throws Exception {
        phone = "9" + String.format("%09d", Math.abs(System.nanoTime()) % 1_000_000_000L);
        wa = "91" + phone;
        String q = "qqzz" + Long.toString(System.nanoTime(), 36).replaceAll("[0-9]", "x");
        say(q);
        assertThat(lastReply()).contains("could not find");
        assertThat(in(() -> search.misses(store, false, 200)).stream().anyMatch(m -> m.query().equals(q))).isTrue();
    }
}
