package com.freshmart.inventory;

import com.freshmart.catalogue.*;
import com.freshmart.common.ApiException;
import com.freshmart.identity.AdminPrincipal;
import com.freshmart.security.TotpService;
import com.freshmart.store.StoreContext;
import com.freshmart.store.StoreService;
import com.freshmart.support.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class InventoryIT extends IntegrationTest {
    @Autowired TestUsers users;
    @Autowired TotpService totp;
    @Autowired TestDb db;
    @Autowired ReservationService reservations;
    @Autowired StoreService stores;
    @Autowired TransactionTemplate tx;
    @Autowired org.springframework.jdbc.core.JdbcTemplate jdbcNoCtx;
    Api api;
    String manager, inventory;
    UUID store;

    @BeforeEach void init() throws Exception {
        api = new Api(mvc, clock, totp);
        manager = api.fullLogin(users.create("MANAGER", true));
        inventory = api.fullLogin(users.create("INVENTORY_STAFF", false));
        store = stores.defaultStore().id();
    }

    private String product(String unitType) throws Exception {
        MvcResult c = api.post("/api/v1/admin/catalogue/categories", manager, "{\"slug\":\"c-" + System.nanoTime() + "\",\"name\":\"C\"}").andReturn();
        MvcResult r = api.post("/api/v1/admin/catalogue/products", manager, "{\"sku\":\"I-" + System.nanoTime() + "\",\"categoryId\":\"" + Api.json(c, "$.id")
                + "\",\"name\":\"Rice\",\"unitType\":\"" + unitType + "\",\"price\":60,\"taxClass\":\"EXEMPT\"}").andExpect(status().isCreated()).andReturn();
        return Api.json(r, "$.id");
    }

    private void stock(String id, String qty, String unit) throws Exception {
        api.post("/api/v1/admin/inventory/" + id + "/adjust", inventory, "{\"kind\":\"OPENING\",\"quantity\":" + qty + ",\"unit\":\"" + unit + "\",\"reason\":\"opening\"}").andExpect(status().isOk());
    }

    private BigDecimal[] row(String id) {
        var m = db.row("SELECT on_hand_qty, reserved_qty FROM inventory WHERE product_id=?::uuid", id);
        return new BigDecimal[]{(BigDecimal) m.get("on_hand_qty"), (BigDecimal) m.get("reserved_qty")};
    }

    private ReservationService.Reservation reserve(String id, String qty, String key, Duration ttl) {
        return StoreContext.callAs(store, () -> reservations.reserve(UUID.fromString(id), Quantity.of(new BigDecimal(qty), Unit.PIECE), "cart-1", ttl, key));
    }

    @Test void stockInKilogramsIsStoredAsGrams() throws Exception {
        String id = product("WEIGHT");
        stock(id, "12.5", "kg");
        assertThat(row(id)[0]).isEqualByComparingTo("12500");
        api.post("/api/v1/admin/inventory/" + id + "/adjust", inventory, "{\"kind\":\"OPENING\",\"quantity\":1,\"unit\":\"l\",\"reason\":\"wrong unit\"}").andExpect(status().isBadRequest());
        api.post("/api/v1/admin/inventory/" + id + "/adjust", inventory, "{\"kind\":\"RECEIPT\",\"quantity\":1.2345,\"unit\":\"kg\",\"reason\":\"x\"}").andExpect(status().isBadRequest());
    }

    @Test void cannotGoNegativeAndEveryChangeLeavesAMovement() throws Exception {
        String id = product("WEIGHT");
        stock(id, "1", "kg");
        api.post("/api/v1/admin/inventory/" + id + "/adjust", inventory, "{\"kind\":\"SPOILAGE\",\"quantity\":2,\"unit\":\"kg\",\"reason\":\"rotten\"}").andExpect(status().isConflict());
        api.post("/api/v1/admin/inventory/" + id + "/adjust", inventory, "{\"kind\":\"SPOILAGE\",\"quantity\":300,\"unit\":\"g\",\"reason\":\"rotten\"}").andExpect(status().isOk());
        assertThat(row(id)[0]).isEqualByComparingTo("700");
        assertThat(db.one("SELECT count(*) FROM inventory_movements WHERE product_id=?::uuid", Integer.class, id)).isEqualTo(2);
        assertThat(db.one("SELECT count(*) FROM audit_logs WHERE action='INVENTORY_SPOILAGE' AND entity_id=?", Integer.class, id)).isEqualTo(1);
    }

    @Test void reasonAndPermissionRequired() throws Exception {
        String id = product("COUNT");
        api.post("/api/v1/admin/inventory/" + id + "/adjust", inventory, "{\"kind\":\"OPENING\",\"quantity\":5,\"unit\":\"piece\",\"reason\":\" \"}").andExpect(status().isBadRequest());
        String support = api.fullLogin(users.create("CUSTOMER_SUPPORT", false));
        api.post("/api/v1/admin/inventory/" + id + "/adjust", support, "{\"kind\":\"OPENING\",\"quantity\":5,\"unit\":\"piece\",\"reason\":\"x\"}").andExpect(status().isForbidden());
        api.get("/api/v1/admin/inventory", support).andExpect(status().isForbidden());
        api.get("/api/v1/admin/inventory", inventory).andExpect(status().isOk());
    }

    @Test void duplicateAdjustmentIdempotencyKeyAppliedOnce() throws Exception {
        String id = product("COUNT");
        String body = "{\"kind\":\"RECEIPT\",\"quantity\":10,\"unit\":\"piece\",\"reason\":\"delivery\",\"idempotencyKey\":\"key-" + System.nanoTime() + "\"}";
        api.post("/api/v1/admin/inventory/" + id + "/adjust", inventory, body).andExpect(status().isOk());
        api.post("/api/v1/admin/inventory/" + id + "/adjust", inventory, body).andExpect(status().isConflict());
        assertThat(row(id)[0]).isEqualByComparingTo("10");
    }

    @Test void movementLedgerAndCheckConstraintsAreEnforcedByTheDatabase() throws Exception {
        String id = product("COUNT");
        stock(id, "5", "piece");
        assertThatThrownBy(() -> StoreContext.runAs(store, () -> tx.executeWithoutResult(s ->
                jdbcNoCtx.update("UPDATE inventory_movements SET reason='tampered' WHERE product_id=?::uuid", id)))).isInstanceOf(Exception.class);
        assertThatThrownBy(() -> StoreContext.runAs(store, () -> tx.executeWithoutResult(s ->
                jdbcNoCtx.update("DELETE FROM inventory_movements WHERE product_id=?::uuid", id)))).isInstanceOf(Exception.class);
        assertThatThrownBy(() -> StoreContext.runAs(store, () -> tx.executeWithoutResult(s ->
                jdbcNoCtx.update("UPDATE inventory SET on_hand_qty = -1 WHERE product_id=?::uuid", id)))).isInstanceOf(Exception.class);
        assertThatThrownBy(() -> StoreContext.runAs(store, () -> tx.executeWithoutResult(s ->
                jdbcNoCtx.update("UPDATE inventory SET reserved_qty = 99 WHERE product_id=?::uuid", id)))).isInstanceOf(Exception.class);
        assertThat(row(id)[0]).isEqualByComparingTo("5");
    }

    @Test void twoBuyersForTheLastUnitExactlyOneWins() throws Exception {
        String id = product("COUNT");
        stock(id, "1", "piece");
        int wins = race(2, i -> StoreContext.callAs(store, () -> reservations.reserve(UUID.fromString(id), Quantity.of(BigDecimal.ONE, Unit.PIECE), "buyer-" + i, Duration.ofMinutes(10), "key-last-" + id + i)));
        assertThat(wins).isEqualTo(1);
        assertThat(row(id)[1]).isEqualByComparingTo("1");
    }

    @Test void heavyContentionNeverOversells() throws Exception {
        String id = product("WEIGHT");
        stock(id, "10", "kg");                                            // 10,000 g
        int threads = 40;                                                 // 40 buyers x 500 g = 20 kg demand for 10 kg
        int wins = race(threads, i -> StoreContext.callAs(store, () -> reservations.reserve(UUID.fromString(id), Quantity.of(new BigDecimal("500"), Unit.G), "b" + i, Duration.ofMinutes(10), "key-heavy-" + id + "-" + i)));
        assertThat(wins).isEqualTo(20);
        BigDecimal[] r = row(id);
        assertThat(r[1]).isEqualByComparingTo("10000");
        assertThat(r[0]).isEqualByComparingTo("10000");
        assertThat(db.one("SELECT count(*) FROM stock_reservations WHERE product_id=?::uuid AND status='ACTIVE'", Integer.class, id)).isEqualTo(20);
    }

    @Test void concurrentSpoilageCannotConsumeReservedStock() throws Exception {
        String id = product("COUNT");
        stock(id, "10", "piece");
        reserve(id, "6", "key-res-" + id, Duration.ofMinutes(10));                       // 6 reserved, 4 free
        AtomicInteger ok = new AtomicInteger();
        ExecutorService pool = Executors.newFixedThreadPool(8);
        List<Future<?>> fs = new ArrayList<>();
        for (int i = 0; i < 8; i++) fs.add(pool.submit(() -> {
            try { api.post("/api/v1/admin/inventory/" + id + "/adjust", inventory, "{\"kind\":\"SPOILAGE\",\"quantity\":1,\"unit\":\"piece\",\"reason\":\"x\"}").andExpect(status().isOk()); ok.incrementAndGet(); }
            catch (AssertionError | Exception e) { /* conflict expected */ }
        }));
        for (var f : fs) f.get(30, TimeUnit.SECONDS);
        pool.shutdown();
        assertThat(ok.get()).isEqualTo(4);
        assertThat(row(id)[0]).isEqualByComparingTo("6");
        assertThat(row(id)[1]).isEqualByComparingTo("6");
    }

    @Test void reservationIsIdempotentPerKey() throws Exception {
        String id = product("COUNT");
        stock(id, "5", "piece");
        var a = reserve(id, "2", "key-idem-" + id, Duration.ofMinutes(5));
        var b = reserve(id, "2", "key-idem-" + id, Duration.ofMinutes(5));
        assertThat(b.id()).isEqualTo(a.id());
        assertThat(row(id)[1]).isEqualByComparingTo("2");
        assertThatThrownBy(() -> reserve(id, "3", "key-idem-" + id, Duration.ofMinutes(5))).isInstanceOf(ApiException.class);
    }

    @Test void releaseCommitAndExpiryResolveExactlyOnce() throws Exception {
        String id = product("COUNT");
        stock(id, "10", "piece");
        var released = reserve(id, "3", "key-rel-" + id, Duration.ofMinutes(5));
        StoreContext.runAs(store, () -> reservations.release(released.id(), "payment failed"));
        StoreContext.runAs(store, () -> reservations.release(released.id(), "again"));           // idempotent
        assertThat(row(id)[1]).isEqualByComparingTo("0");

        var sold = reserve(id, "4", "key-sold-" + id, Duration.ofMinutes(5));
        StoreContext.runAs(store, () -> reservations.commit(sold.id(), "order-1"));
        assertThat(row(id)[0]).isEqualByComparingTo("6");
        assertThat(row(id)[1]).isEqualByComparingTo("0");
        assertThatThrownBy(() -> StoreContext.runAs(store, () -> reservations.commit(sold.id(), "order-1"))).isInstanceOf(ApiException.class);   // no double sale
        assertThatThrownBy(() -> StoreContext.runAs(store, () -> reservations.release(sold.id(), "late"))).isInstanceOf(ApiException.class);

        var stale = reserve(id, "2", "key-exp-" + id, Duration.ofMinutes(5));
        assertThat(row(id)[1]).isEqualByComparingTo("2");
        clock.advance(Duration.ofMinutes(6));
        int expired = StoreContext.callAs(store, () -> reservations.expireDue(100));
        assertThat(expired).isGreaterThanOrEqualTo(1);
        assertThat(row(id)[1]).isEqualByComparingTo("0");
        assertThatThrownBy(() -> StoreContext.runAs(store, () -> reservations.commit(stale.id(), "late-order"))).isInstanceOf(ApiException.class);   // expired cannot be sold
        assertThat(StoreContext.callAs(store, () -> reservations.expireDue(100))).isZero();      // sweep is repeatable
    }

    @Test void concurrentCommitAndExpirySweepNeverDoubleReleases() throws Exception {
        String id = product("COUNT");
        stock(id, "10", "piece");
        for (int round = 0; round < 10; round++) {
            var r = reserve(id, "1", "key-race-" + id + round, Duration.ofMinutes(1));
            clock.advance(Duration.ofMinutes(2));
            var outcomes = new ConcurrentLinkedQueue<String>();
            ExecutorService pool = Executors.newFixedThreadPool(2);
            var start = new CountDownLatch(1);
            var f1 = pool.submit(() -> { start.await(); try { StoreContext.runAs(store, () -> reservations.commit(r.id(), "o")); outcomes.add("commit"); } catch (ApiException e) { outcomes.add("lost"); } return null; });
            var f2 = pool.submit(() -> { start.await(); StoreContext.runAs(store, () -> reservations.expireDue(100)); outcomes.add("sweep"); return null; });
            start.countDown(); f1.get(30, TimeUnit.SECONDS); f2.get(30, TimeUnit.SECONDS); pool.shutdown();
            BigDecimal[] s = row(id);
            assertThat(s[1]).isEqualByComparingTo("0");                                  // never negative / never stuck
            assertThat(s[0]).isBetween(new BigDecimal("0"), new BigDecimal("10"));
            // a unit leaves on-hand only if the commit won; the sweep alone must not reduce on-hand
            String st = db.one("SELECT status FROM stock_reservations WHERE id=?::uuid", String.class, r.id().toString());
            assertThat(st).isIn("COMMITTED", "EXPIRED");
            if (st.equals("COMMITTED")) stock(id, "1", "piece");                          // restock the sold unit for the next round
        }
        assertThat(row(id)[0]).isEqualByComparingTo("10");
    }

    @Test void inactiveProductsCannotBeReserved() throws Exception {
        String id = product("COUNT");
        stock(id, "5", "piece");
        db.update("UPDATE products SET active=false WHERE id=?::uuid", id);
        assertThatThrownBy(() -> reserve(id, "1", "key-inactive-" + id, Duration.ofMinutes(5))).isInstanceOf(ApiException.class);
    }

    @Test void lowStockListFlagsItemsAtOrBelowThreshold() throws Exception {
        String id = product("WEIGHT");
        stock(id, "2", "kg");
        api.put("/api/v1/admin/inventory/" + id + "/reorder-threshold", inventory, "{\"quantity\":3,\"unit\":\"kg\"}").andExpect(status().isNoContent());
        assertThat(api.get("/api/v1/admin/inventory?lowOnly=true&size=100", inventory).andReturn().getResponse().getContentAsString()).contains(id);
    }

    private int race(int n, java.util.function.IntFunction<Object> action) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(n);
        CountDownLatch go = new CountDownLatch(1);
        List<Future<Boolean>> fs = new ArrayList<>();
        for (int i = 0; i < n; i++) { final int k = i; fs.add(pool.submit(() -> { go.await(); try { action.apply(k); return true; } catch (ApiException e) { return false; } })); }
        go.countDown();
        int wins = 0;
        for (var f : fs) if (f.get(60, TimeUnit.SECONDS)) wins++;
        pool.shutdown();
        return wins;
    }
}
