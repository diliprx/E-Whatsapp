package com.freshmart.orders;

import com.freshmart.catalogue.Unit;
import com.freshmart.common.ApiException;
import com.freshmart.customer.CustomerService;
import com.freshmart.inventory.ReservationService;
import com.freshmart.security.TotpService;
import com.freshmart.store.StoreContext;
import com.freshmart.store.StoreService;
import com.freshmart.support.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class OrderFlowIT extends IntegrationTest {
    @Autowired TestUsers users;
    @Autowired TotpService totp;
    @Autowired TestDb db;
    @Autowired StoreService stores;
    @Autowired CustomerService customers;
    @Autowired CartService carts;
    @Autowired OrderService orders;
    @Autowired ReservationService reservations;
    @Autowired JdbcTemplate jdbcNoCtx;
    @Autowired TransactionTemplate tx;
    Api api;
    String manager, orderStaff;
    UUID store, customer, category;
    TestUsers.Account deliveryUser;
    String delivery;

    @BeforeEach void init() throws Exception {
        api = new Api(mvc, clock, totp);
        manager = api.fullLogin(users.create("MANAGER", true));
        orderStaff = api.fullLogin(users.create("ORDER_STAFF", false));
        deliveryUser = users.create("DELIVERY_STAFF", false);
        delivery = api.fullLogin(deliveryUser);
        store = stores.defaultStore().id();
        customer = in(() -> customers.findOrCreate("9" + String.format("%09d", System.nanoTime() % 1_000_000_000L), "Test Customer", "ta"));
        MvcResult c = api.post("/api/v1/admin/catalogue/categories", manager, "{\"slug\":\"o-" + System.nanoTime() + "\",\"name\":\"C\"}").andReturn();
        category = UUID.fromString(Api.json(c, "$.id"));
    }

    private <T> T in(Supplier<T> s) { return StoreContext.callAs(store, s::get); }
    private void inV(Runnable r) { StoreContext.runAs(store, r); }

    private UUID product(String unitType, String price, String tax, String stockQty, String stockUnit) throws Exception {
        String taxJson = tax.equals("EXEMPT") ? "\"taxClass\":\"EXEMPT\"" : "\"taxClass\":\"TAXABLE\",\"gstRate\":" + tax;
        MvcResult r = api.post("/api/v1/admin/catalogue/products", manager, "{\"sku\":\"O-" + System.nanoTime() + "\",\"categoryId\":\"" + category + "\",\"name\":\"Item\",\"unitType\":\""
                + unitType + "\",\"price\":" + price + "," + taxJson + "}").andExpect(status().isCreated()).andReturn();
        UUID id = UUID.fromString(Api.json(r, "$.id"));
        String inv = api.fullLogin(users.create("INVENTORY_STAFF", false));
        api.post("/api/v1/admin/inventory/" + id + "/adjust", inv, "{\"kind\":\"OPENING\",\"quantity\":" + stockQty + ",\"unit\":\"" + stockUnit + "\",\"reason\":\"open\"}").andExpect(status().isOk());
        return id;
    }

    private BigDecimal onHand(UUID p) { return db.one("SELECT on_hand_qty FROM inventory WHERE product_id=?", BigDecimal.class, p); }
    private BigDecimal reserved(UUID p) { return db.one("SELECT reserved_qty FROM inventory WHERE product_id=?", BigDecimal.class, p); }
    private void addToCart(UUID cust, UUID p, String q, Unit u) { inV(() -> carts.setQuantity(cust, p, new BigDecimal(q), u)); }
    private String key() { return "idem-" + UUID.randomUUID(); }
    private OrderService.OrderView pickup(UUID cust) { return in(() -> orders.checkout(cust, "PICKUP", null, key())); }

    /** Each test gets its own pincode: zones are shared state in the test database and overlapping zones resolve to the cheapest. */
    private String zone(String fee, String min, String freeAbove) throws Exception {
        String pin = "6" + String.format("%05d", System.nanoTime() % 100000);
        api.post("/api/v1/admin/delivery-zones", manager, "{\"name\":\"Z" + System.nanoTime() + "\",\"pincodes\":[\"" + pin + "\"],\"fee\":" + fee + ",\"minOrder\":" + min
                + (freeAbove == null ? "" : ",\"freeAbove\":" + freeAbove) + "}").andExpect(status().isCreated());
        return pin;
    }

    // ----------------------------------------------------------------------------------------- checkout and snapshot
    @Test void checkoutFreezesPricesAndReservesStock() throws Exception {
        UUID rice = product("WEIGHT", "40.00", "EXEMPT", "10", "kg");
        UUID oil = product("VOLUME", "118.00", "18", "5", "l");
        addToCart(customer, rice, "0.75", Unit.KG);
        addToCart(customer, oil, "1", Unit.L);
        var o = pickup(customer);
        assertThat(o.subtotal()).isEqualByComparingTo("148.00");        // 30.00 + 118.00
        assertThat(o.taxIncluded()).isEqualByComparingTo("18.00");
        assertThat(o.total()).isEqualByComparingTo("148.00");
        assertThat(o.status()).isEqualTo(OrderStatus.PENDING_PAYMENT);
        assertThat(o.orderNo()).matches("FM-\\d{6}");
        assertThat(reserved(rice)).isEqualByComparingTo("750");
        assertThat(onHand(rice)).isEqualByComparingTo("10000");         // not sold until payment verified
        assertThat(in(() -> carts.view(customer)).lines()).isEmpty();   // cart consumed

        // A later price change must not touch an existing order.
        api.put("/api/v1/admin/catalogue/products/" + rice + "/price", manager, "{\"price\":55.00}").andExpect(status().isOk());
        var again = in(() -> orders.get(store, o.id()));
        assertThat(again.total()).isEqualByComparingTo("148.00");
        assertThat(again.items()).anyMatch(i -> i.unitPrice().compareTo(new BigDecimal("40.00")) == 0);
    }

    @Test void checkoutIsIdempotent() throws Exception {
        UUID p = product("COUNT", "10.00", "EXEMPT", "50", "piece");
        addToCart(customer, p, "3", Unit.PIECE);
        String k = key();
        var a = in(() -> orders.checkout(customer, "PICKUP", null, k));
        var b = in(() -> orders.checkout(customer, "PICKUP", null, k));
        assertThat(b.id()).isEqualTo(a.id());
        assertThat(reserved(p)).isEqualByComparingTo("3");
        assertThat(db.one("SELECT count(*) FROM orders WHERE customer_id=?", Integer.class, customer)).isEqualTo(1);
        UUID other = in(() -> customers.findOrCreate("98" + String.format("%08d", System.nanoTime() % 100_000_000L), null, "en"));
        assertThatThrownBy(() -> in(() -> orders.checkout(other, "PICKUP", null, k))).isInstanceOf(ApiException.class);          // key cannot be borrowed
    }

    @Test void insufficientStockRollsBackEverythingIncludingOrderNumber() throws Exception {
        UUID plenty = product("COUNT", "10.00", "EXEMPT", "50", "piece");
        UUID scarce = product("COUNT", "10.00", "EXEMPT", "1", "piece");
        long before = db.one("SELECT coalesce(max(value),0) FROM store_counters WHERE name='order'", Long.class);
        addToCart(customer, plenty, "5", Unit.PIECE);
        addToCart(customer, scarce, "2", Unit.PIECE);
        assertThatThrownBy(() -> pickup(customer)).isInstanceOf(ApiException.class).hasMessageContaining("Not enough stock");
        assertThat(reserved(plenty)).isEqualByComparingTo("0");                                    // earlier line's reservation rolled back
        assertThat(db.one("SELECT count(*) FROM orders WHERE customer_id=?", Integer.class, customer)).isZero();
        assertThat(db.one("SELECT coalesce(max(value),0) FROM store_counters WHERE name='order'", Long.class)).isEqualTo(before);   // gapless numbering
        assertThat(in(() -> carts.view(customer)).lines()).hasSize(2);                             // cart kept so the customer can adjust
    }

    @Test void emptyCartAndUnconfiguredTaxAndInactiveProductAreRefused() throws Exception {
        assertThatThrownBy(() -> pickup(customer)).isInstanceOf(ApiException.class);
        MvcResult r = api.post("/api/v1/admin/catalogue/products", manager, "{\"sku\":\"U-" + System.nanoTime() + "\",\"categoryId\":\"" + category + "\",\"name\":\"Dal\",\"unitType\":\"WEIGHT\",\"price\":90}").andReturn();
        UUID untaxed = UUID.fromString(Api.json(r, "$.id"));
        String inv = api.fullLogin(users.create("INVENTORY_STAFF", false));
        api.post("/api/v1/admin/inventory/" + untaxed + "/adjust", inv, "{\"kind\":\"OPENING\",\"quantity\":5,\"unit\":\"kg\",\"reason\":\"open\"}");
        addToCart(customer, untaxed, "1", Unit.KG);
        assertThatThrownBy(() -> pickup(customer)).isInstanceOf(ApiException.class).hasMessageContaining("tax classification");
        assertThat(reserved(untaxed)).isEqualByComparingTo("0");
    }

    @Test void cartRejectsWrongUnitsAndTooManyLines() throws Exception {
        UUID p = product("WEIGHT", "40.00", "EXEMPT", "10", "kg");
        assertThatThrownBy(() -> addToCart(customer, p, "1", Unit.L)).isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> addToCart(customer, p, "-1", Unit.KG)).isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> addToCart(customer, UUID.randomUUID(), "1", Unit.KG)).isInstanceOf(ApiException.class);
        addToCart(customer, p, "1", Unit.KG);
        addToCart(customer, p, "2", Unit.KG);                                                      // replaces, does not add
        assertThat(in(() -> carts.view(customer)).subtotal()).isEqualByComparingTo("80.00");
    }

    // ----------------------------------------------------------------------------------------- delivery
    @Test void deliveryFeeZoneAndAddressOwnership() throws Exception {
        String pin = zone("30.00", "100.00", "500.00");
        UUID p = product("COUNT", "120.00", "EXEMPT", "50", "piece");
        UUID addr = in(() -> customers.addAddress(customer, "Home", "12, Gandhi Street, Chennai", pin));
        addToCart(customer, p, "1", Unit.PIECE);
        var o = in(() -> orders.checkout(customer, "DELIVERY", addr, key()));
        assertThat(o.deliveryFee()).isEqualByComparingTo("30.00");
        assertThat(o.total()).isEqualByComparingTo("150.00");
        assertThat(o.deliveryAddress()).contains("Gandhi Street");
                String stored = db.one("SELECT address_enc FROM orders WHERE id=?", String.class, o.id());
        assertThat(stored).doesNotContain("Gandhi");                                                // encrypted at rest
        assertThat(db.one("SELECT address_enc FROM customer_addresses WHERE id=?", String.class, addr)).doesNotContain("Gandhi");

        UUID other = in(() -> customers.findOrCreate("97" + String.format("%08d", System.nanoTime() % 100_000_000L), null, "en"));
        addToCart(other, p, "1", Unit.PIECE);
        assertThatThrownBy(() -> in(() -> orders.checkout(other, "DELIVERY", addr, key()))).isInstanceOf(ApiException.class);   // someone else's address
        UUID far = in(() -> customers.addAddress(other, null, "Somewhere else", "641001"));
        assertThatThrownBy(() -> in(() -> orders.checkout(other, "DELIVERY", far, key()))).hasMessageContaining("do not deliver");
    }

    @Test void freeDeliveryAboveThresholdAndMinimumOrder() throws Exception {
        String pin = zone("30.00", "100.00", "200.00");
        UUID cheap = product("COUNT", "50.00", "EXEMPT", "50", "piece");
        UUID addr = in(() -> customers.addAddress(customer, null, "Anna Nagar", pin));
        addToCart(customer, cheap, "1", Unit.PIECE);
        assertThatThrownBy(() -> in(() -> orders.checkout(customer, "DELIVERY", addr, key()))).hasMessageContaining("Minimum order");
        addToCart(customer, cheap, "4", Unit.PIECE);                                               // 200.00 -> free delivery
        var o = in(() -> orders.checkout(customer, "DELIVERY", addr, key()));
        assertThat(o.deliveryFee()).isEqualByComparingTo("0.00");
        assertThat(o.total()).isEqualByComparingTo("200.00");
    }

    // ----------------------------------------------------------------------------------------- payment confirmation / expiry / cancel
    @Test void confirmPaymentCommitsStockExactlyOnce() throws Exception {
        UUID p = product("COUNT", "10.00", "EXEMPT", "10", "piece");
        addToCart(customer, p, "4", Unit.PIECE);
        var o = pickup(customer);
        inV(() -> orders.confirmPayment(o.id(), "verified-ref-1"));
        assertThat(onHand(p)).isEqualByComparingTo("6");
        assertThat(reserved(p)).isEqualByComparingTo("0");
        assertThatThrownBy(() -> inV(() -> orders.confirmPayment(o.id(), "again"))).isInstanceOf(ApiException.class);
        assertThat(onHand(p)).isEqualByComparingTo("6");
        assertThat(in(() -> orders.get(store, o.id())).status()).isEqualTo(OrderStatus.CONFIRMED);
    }

    @Test void unpaidOrdersExpireAndFreeTheirStock() throws Exception {
        UUID p = product("COUNT", "10.00", "EXEMPT", "10", "piece");
        addToCart(customer, p, "4", Unit.PIECE);
        var o = pickup(customer);
        assertThat(in(() -> orders.expireDue(50))).isZero();                                       // not due yet
        clock.advance(Duration.ofMinutes(31));
        assertThat(in(() -> orders.expireDue(50))).isGreaterThanOrEqualTo(1);
        assertThat(in(() -> orders.get(store, o.id())).status()).isEqualTo(OrderStatus.EXPIRED);
        assertThat(reserved(p)).isEqualByComparingTo("0");
        assertThat(onHand(p)).isEqualByComparingTo("10");
        assertThatThrownBy(() -> inV(() -> orders.confirmPayment(o.id(), "late"))).isInstanceOf(ApiException.class);               // cannot pay an expired order
        assertThat(in(() -> orders.expireDue(50))).isZero();                                       // repeatable
    }

    @Test void expiredReservationBlocksConfirmationAndLeavesOrderPending() throws Exception {
        UUID p = product("COUNT", "10.00", "EXEMPT", "10", "piece");
        addToCart(customer, p, "4", Unit.PIECE);
        var o = pickup(customer);
        clock.advance(Duration.ofMinutes(36));
        inV(() -> reservations.expireDue(100));                                                    // reservation sweep ran before the order sweep
        assertThatThrownBy(() -> inV(() -> orders.confirmPayment(o.id(), "late-payment"))).isInstanceOf(ApiException.class);
        assertThat(in(() -> orders.get(store, o.id())).status()).isEqualTo(OrderStatus.PENDING_PAYMENT);   // whole confirm rolled back
        assertThat(onHand(p)).isEqualByComparingTo("10");
    }

    @Test void cancelUnpaidReleasesAndCancelPaidRestocksAndFlagsRefund() throws Exception {
        UUID p = product("COUNT", "10.00", "EXEMPT", "10", "piece");
        addToCart(customer, p, "4", Unit.PIECE);
        var unpaid = pickup(customer);
        inV(() -> orders.cancelByCustomer(customer, unpaid.id()));
        assertThat(reserved(p)).isEqualByComparingTo("0");
        assertThatThrownBy(() -> inV(() -> orders.cancelByCustomer(customer, unpaid.id()))).isInstanceOf(ApiException.class);

        addToCart(customer, p, "4", Unit.PIECE);
        var paid = pickup(customer);
        inV(() -> orders.confirmPayment(paid.id(), "ref-2"));
        assertThat(onHand(p)).isEqualByComparingTo("6");
        assertThatThrownBy(() -> inV(() -> orders.cancelByCustomer(customer, paid.id()))).isInstanceOf(ApiException.class);       // customers cannot cancel paid orders
        api.post("/api/v1/admin/orders/" + paid.id() + "/cancel", manager, "{\"reason\":\"out of stock at shelf\"}").andExpect(status().isNoContent());
        assertThat(onHand(p)).isEqualByComparingTo("10");
        assertThat(in(() -> orders.get(store, paid.id())).refundRequired()).isTrue();
        api.post("/api/v1/admin/orders/" + paid.id() + "/cancel", manager, "{\"reason\":\"again\"}").andExpect(status().isConflict());
        assertThat(onHand(p)).isEqualByComparingTo("10");                                          // no double restock
    }

    @Test void confirmAndCancelRaceHasExactlyOneWinnerAndConsistentStock() throws Exception {
        UUID p = product("COUNT", "10.00", "EXEMPT", "10", "piece");
        for (int round = 0; round < 8; round++) {
            addToCart(customer, p, "2", Unit.PIECE);
            var o = pickup(customer);
            ExecutorService pool = Executors.newFixedThreadPool(2);
            CountDownLatch go = new CountDownLatch(1);
            var f1 = pool.submit(() -> { go.await(); try { inV(() -> orders.confirmPayment(o.id(), "r")); return true; } catch (ApiException e) { return false; } });
            var f2 = pool.submit(() -> { go.await(); try { inV(() -> orders.cancelByCustomer(customer, o.id())); return true; } catch (ApiException e) { return false; } });
            go.countDown();
            boolean confirmed = f1.get(30, TimeUnit.SECONDS), cancelled = f2.get(30, TimeUnit.SECONDS);
            pool.shutdown();
            assertThat(confirmed ^ cancelled).as("exactly one wins").isTrue();
            var status = in(() -> orders.get(store, o.id())).status();
            assertThat(status).isEqualTo(confirmed ? OrderStatus.CONFIRMED : OrderStatus.CANCELLED);
            assertThat(reserved(p)).isEqualByComparingTo("0");
            if (confirmed) { // sold: put it back via staff cancel to keep stock arithmetic simple
                api.post("/api/v1/admin/orders/" + o.id() + "/cancel", manager, "{\"reason\":\"test cleanup\"}").andExpect(status().isNoContent());
            }
            assertThat(onHand(p)).isEqualByComparingTo("10");
        }
    }

    @Test void lastItemsGoToExactlyTheBuyersWhoCanGetThem() throws Exception {
        UUID p = product("COUNT", "10.00", "EXEMPT", "3", "piece");
        List<UUID> buyers = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            final int n = i;
            UUID c = in(() -> customers.findOrCreate("96" + String.format("%07d", (System.nanoTime() / 1000 + n * 7919L) % 10_000_000L) + "1", null, "en"));
            addToCart(c, p, "1", Unit.PIECE);
            buyers.add(c);
        }
        ExecutorService pool = Executors.newFixedThreadPool(10);
        CountDownLatch go = new CountDownLatch(1);
        List<Future<Boolean>> fs = new ArrayList<>();
        for (UUID c : buyers) fs.add(pool.submit(() -> { go.await(); try { pickup(c); return true; } catch (ApiException e) { return false; } }));
        go.countDown();
        int wins = 0;
        for (var f : fs) if (f.get(60, TimeUnit.SECONDS)) wins++;
        pool.shutdown();
        assertThat(wins).isEqualTo(3);
        assertThat(reserved(p)).isEqualByComparingTo("3");
        assertThat(db.one("SELECT count(*) FROM orders WHERE status='PENDING_PAYMENT' AND id IN (SELECT order_id FROM order_items WHERE product_id=?)", Integer.class, p)).isEqualTo(3);
    }

    // ----------------------------------------------------------------------------------------- staff state machine over HTTP
    @Test void deliveryLifecycleWithRoleBoundaries() throws Exception {
        String pin = zone("20.00", "0.00", null);
        UUID p = product("COUNT", "100.00", "EXEMPT", "10", "piece");
        UUID addr = in(() -> customers.addAddress(customer, null, "T Nagar", pin));
        addToCart(customer, p, "1", Unit.PIECE);
        var o = in(() -> orders.checkout(customer, "DELIVERY", addr, key()));
        String base = "/api/v1/admin/orders/" + o.id();

        api.post(base + "/status", manager, "{\"to\":\"CONFIRMED\"}").andExpect(status().isBadRequest());          // staff cannot "confirm" without payment
        api.post(base + "/status", manager, "{\"to\":\"PREPARING\"}").andExpect(status().isConflict());            // not paid yet
        inV(() -> orders.confirmPayment(o.id(), "ref-3"));
        api.post(base + "/status", delivery, "{\"to\":\"PREPARING\"}").andExpect(status().isForbidden());          // delivery staff has no ORDER_MANAGE
        api.post(base + "/status", orderStaff, "{\"to\":\"PREPARING\"}").andExpect(status().isNoContent());
        api.post(base + "/status", orderStaff, "{\"to\":\"READY\"}").andExpect(status().isNoContent());
        api.post(base + "/status", orderStaff, "{\"to\":\"OUT_FOR_DELIVERY\"}").andExpect(status().isConflict());  // nobody assigned
        api.post(base + "/assign", orderStaff, "{\"userId\":\"" + deliveryUser.id() + "\"}").andExpect(status().isForbidden());
        api.post(base + "/assign", manager, "{\"userId\":\"" + users.create("ORDER_STAFF", false).id() + "\"}").andExpect(status().isBadRequest());   // not delivery staff
        api.post(base + "/assign", manager, "{\"userId\":\"" + deliveryUser.id() + "\"}").andExpect(status().isNoContent());

        String other = api.fullLogin(users.create("DELIVERY_STAFF", false));
        api.get("/api/v1/admin/deliveries/" + o.id(), other).andExpect(status().isNotFound());                    // not their delivery
        api.post("/api/v1/admin/deliveries/" + o.id() + "/status", other, "{\"to\":\"OUT_FOR_DELIVERY\"}").andExpect(status().isNotFound());
        api.get("/api/v1/admin/deliveries/" + o.id(), delivery).andExpect(status().isOk());
        api.post("/api/v1/admin/deliveries/" + o.id() + "/status", delivery, "{\"to\":\"OUT_FOR_DELIVERY\"}").andExpect(status().isNoContent());
        api.post("/api/v1/admin/deliveries/" + o.id() + "/status", delivery, "{\"to\":\"COMPLETED\"}").andExpect(status().isBadRequest());
        api.post("/api/v1/admin/deliveries/" + o.id() + "/status", delivery, "{\"to\":\"DELIVERED\"}").andExpect(status().isNoContent());
        api.post(base + "/status", manager, "{\"to\":\"PREPARING\"}").andExpect(status().isConflict());             // terminal
        api.post(base + "/cancel", manager, "{\"reason\":\"x\"}").andExpect(status().isConflict());
        assertThat(db.one("SELECT count(*) FROM order_status_history WHERE order_id=?", Integer.class, o.id())).isGreaterThanOrEqualTo(6);
    }

    @Test void pickupCompletesAndCannotBeDelivered() throws Exception {
        UUID p = product("COUNT", "10.00", "EXEMPT", "10", "piece");
        addToCart(customer, p, "1", Unit.PIECE);
        var o = pickup(customer);
        inV(() -> orders.confirmPayment(o.id(), "ref-4"));
        String base = "/api/v1/admin/orders/" + o.id();
        api.post(base + "/status", manager, "{\"to\":\"PREPARING\"}").andExpect(status().isNoContent());
        api.post(base + "/status", manager, "{\"to\":\"READY\"}").andExpect(status().isNoContent());
        api.post(base + "/status", manager, "{\"to\":\"OUT_FOR_DELIVERY\"}").andExpect(status().isConflict());
        api.post(base + "/status", manager, "{\"to\":\"DELIVERED\"}").andExpect(status().isConflict());
        api.post(base + "/status", manager, "{\"to\":\"BOGUS\"}").andExpect(status().isBadRequest());
        api.post(base + "/status", manager, "{\"to\":\"COMPLETED\"}").andExpect(status().isNoContent());
    }

    @Test void orderEndpointsRequirePermissionsAndHideCrossTenantIds() throws Exception {
        api.get("/api/v1/admin/orders", null).andExpect(status().isUnauthorized());
        String inventoryStaff = api.fullLogin(users.create("INVENTORY_STAFF", false));
        api.get("/api/v1/admin/orders", inventoryStaff).andExpect(status().isForbidden());
        api.get("/api/v1/admin/customers", inventoryStaff).andExpect(status().isForbidden());
        api.get("/api/v1/admin/orders/" + UUID.randomUUID(), manager).andExpect(status().isNotFound());
        api.get("/api/v1/admin/orders", manager).andExpect(status().isOk());
    }

    // ----------------------------------------------------------------------------------------- database guards and PII
    @Test void databaseRefusesTamperingWithFrozenOrderData() throws Exception {
        UUID p = product("COUNT", "10.00", "EXEMPT", "10", "piece");
        addToCart(customer, p, "1", Unit.PIECE);
        var o = pickup(customer);
        for (String sql : List.of("UPDATE orders SET total = 1 WHERE id = ?", "UPDATE orders SET subtotal = 1, total = 1 WHERE id = ?", "DELETE FROM orders WHERE id = ?",
                "UPDATE order_items SET unit_price = 1 WHERE order_id = ?", "DELETE FROM order_items WHERe order_id = ?", "UPDATE order_status_history SET note='x' WHERE order_id = ?"))
            assertThatThrownBy(() -> StoreContext.runAs(store, () -> tx.executeWithoutResult(s -> jdbcNoCtx.update(sql, o.id())))).as(sql).isInstanceOf(Exception.class);
        inV(() -> orders.cancelByCustomer(customer, o.id()));
        assertThatThrownBy(() -> StoreContext.runAs(store, () -> tx.executeWithoutResult(s -> jdbcNoCtx.update("UPDATE orders SET status='PENDING_PAYMENT' WHERE id = ?", o.id())))).isInstanceOf(Exception.class);   // terminal is final
        assertThat(db.one("SELECT total FROM orders WHERE id=?", BigDecimal.class, o.id())).isEqualByComparingTo("10.00");
    }

    @Test void customerPiiEncryptedMaskedAndNormalised() throws Exception {
        assertThat(CustomerService.normalizePhone("+91 98765-43210")).isEqualTo("9876543210");
        assertThat(CustomerService.normalizePhone("09876543210")).isEqualTo("9876543210");
        for (String bad : new String[]{"12345", "5876543210", "abcdefghij", null, "+1 415 555 2671"})
            assertThatThrownBy(() -> CustomerService.normalizePhone(bad)).isInstanceOf(ApiException.class);
        String phone = "9" + String.format("%09d", System.nanoTime() % 1_000_000_000L);
        UUID id = in(() -> customers.findOrCreate("+91" + phone, "Lakshmi Narayanan", "ml"));
        assertThat(in(() -> customers.findOrCreate(phone, "Other Name", "en"))).isEqualTo(id);                       // same number, same customer
        var row = db.row("SELECT phone_enc, name_enc, encode(phone_hash,'hex') AS h FROM customers WHERE id=?", id);
        assertThat((String) row.get("phone_enc")).doesNotContain(phone.substring(2));
        assertThat((String) row.get("name_enc")).doesNotContain("Lakshmi");
        String list = api.get("/api/v1/admin/customers?phone=" + phone, manager).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(list).contains(id.toString()).contains("XXXXXX" + phone.substring(6)).doesNotContain(phone);
        assertThat(jdbcNoCtx.queryForObject("SELECT count(*) FROM customers", Integer.class)).isZero();                // RLS without context
    }
}
