package com.freshmart.promotion;

import com.freshmart.common.Hashing;
import com.freshmart.customer.CustomerService;
import com.freshmart.store.StoreContext;
import com.freshmart.store.StoreService;
import com.freshmart.support.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Coupons, loyalty points and consent, exercised end to end through the real WhatsApp webhook and the admin API. */
class PromotionIT extends IntegrationTest {
    @Autowired TestUsers users;
    @Autowired TestDb db;
    @Autowired StoreService stores;
    @Autowired CustomerService customers;
    @Autowired com.freshmart.whatsapp.ConversationService messages;
    @Autowired com.freshmart.security.TotpService totp;
    @Autowired com.freshmart.whatsapp.OutboxService outbox;
    Api api;
    String manager, inventory, finance, orderStaff, support;
    UUID store, category;

    @BeforeEach void init() throws Exception {
        api = new Api(mvc, clock, totp);
        manager = api.fullLogin(users.create("MANAGER", true));
        inventory = api.fullLogin(users.create("INVENTORY_STAFF", false));
        finance = api.fullLogin(users.create("FINANCE_STAFF", true));
        orderStaff = api.fullLogin(users.create("ORDER_STAFF", false));
        support = api.fullLogin(users.create("CUSTOMER_SUPPORT", false));
        store = stores.defaultStore().id();
        category = UUID.fromString(Api.json(api.post("/api/v1/admin/catalogue/categories", manager, "{\"slug\":\"pr-" + System.nanoTime() + "\",\"name\":\"C\"}").andReturn(), "$.id"));
    }

    /** The database is shared with other test classes: leave no queued chat messages behind for them to trip over. */
    @org.junit.jupiter.api.AfterEach void drainOutbox() {
        for (int i = 0; i < 50; i++) if (StoreContext.callAs(store, () -> outbox.dispatchDue(200)) == 0) break;
    }

    // ---------------------------------------------------------------- helpers
    /** A shopper with their own phone number. */
    private final class Shopper {
        final String phone = "9" + String.format("%09d", Math.abs(System.nanoTime() + new Random().nextInt(1000)) % 1_000_000_000L);
        final String wa = "91" + phone;
        String say(String text) throws Exception {
            String wamid = "wamid.IN" + UUID.randomUUID().toString().replace("-", "");
            String body = "{\"object\":\"whatsapp_business_account\",\"entry\":[{\"id\":\"1\",\"changes\":[{\"field\":\"messages\",\"value\":{\"messaging_product\":\"whatsapp\",\"contacts\":[{\"profile\":{\"name\":\"T\"},\"wa_id\":\""
                    + wa + "\"}],\"messages\":[{\"from\":\"" + wa + "\",\"id\":\"" + wamid + "\",\"timestamp\":\"1\",\"type\":\"text\",\"text\":{\"body\":\"" + text + "\"}}]}}]}]}";
            byte[] b = body.getBytes(StandardCharsets.UTF_8);
            mvc.perform(MockMvcRequestBuilders.post("/webhooks/whatsapp").contentType(MediaType.APPLICATION_JSON).content(b)
                    .header("X-Hub-Signature-256", "sha256=" + Hashing.hmacSha256Hex(WA_APP_SECRET.getBytes(StandardCharsets.UTF_8), b))).andExpect(status().isOk());
            return last();
        }
        UUID id() { return StoreContext.callAs(store, () -> customers.findOrCreate(phone, "x", "en")); }
        String last() {
            var conv = db.one("SELECT id FROM whatsapp_conversations WHERE customer_id=?", UUID.class, id());
            var outs = StoreContext.callAs(store, () -> messages.messages(conv, 200)).stream().filter(m -> m.direction().equals("OUT")).toList();
            return outs.isEmpty() ? "" : outs.get(outs.size() - 1).text();
        }
        String latestOrderNo() { return db.one("SELECT order_no FROM orders WHERE customer_id=? ORDER BY order_no DESC LIMIT 1", String.class, id()); }
        int orders() { return db.one("SELECT count(*) FROM orders WHERE customer_id=?", Integer.class, id()); }
    }

    private String product(String price, int stock) throws Exception {
        String token = "zq" + Long.toString(System.nanoTime(), 36);
        UUID id = UUID.fromString(Api.json(api.post("/api/v1/admin/catalogue/products", manager, "{\"sku\":\"PR-" + System.nanoTime() + "\",\"categoryId\":\"" + category + "\",\"name\":\"" + token
                + "\",\"unitType\":\"COUNT\",\"price\":" + price + ",\"taxClass\":\"EXEMPT\"}").andExpect(status().isCreated()).andReturn(), "$.id"));
        api.post("/api/v1/admin/inventory/" + id + "/adjust", inventory, "{\"kind\":\"OPENING\",\"quantity\":" + stock + ",\"unit\":\"piece\",\"reason\":\"open\"}").andExpect(status().isOk());
        return token;
    }

    private static String code() { return "T" + UUID.randomUUID().toString().replace("-", "").substring(0, 9).toUpperCase(); }

    private String coupon(String code, String kind, String value, String extra) throws Exception {
        String json = "{\"code\":\"" + code + "\",\"kind\":\"" + kind + "\",\"value\":" + value + ",\"validFrom\":\"" + clock.instant().minus(Duration.ofHours(1)) + "\",\"validTo\":\"" + clock.instant().plus(Duration.ofDays(30)) + "\"" + extra + "}";
        return Api.json(api.post("/api/v1/admin/coupons", manager, json).andExpect(status().isCreated()).andReturn(), "$.id");
    }

    /** Fills a cart with `qty` of a fresh product and returns the shopper, ready to type CHECKOUT. */
    private Shopper cartOf(String token, int qty) throws Exception { var s = new Shopper(); s.say(qty + " " + token); return s; }

    private String placePickup(Shopper s, String checkoutText) throws Exception {
        s.say(checkoutText);
        return s.say("1");
    }

    private String payAndConfirm(Shopper s, String orderNo, String amount) throws Exception {
        String claimReply = s.say("paid R" + UUID.randomUUID().toString().replace("-", "").substring(0, 12).toUpperCase());
        assertThat(claimReply).as("reply to the payment claim for " + orderNo).contains("not confirmed until then");
        String payId = db.one("SELECT p.id::text FROM payments p JOIN orders o ON o.id=p.order_id WHERE o.order_no=?", String.class, orderNo);
        api.post("/api/v1/admin/payments/" + payId + "/verify", finance, "{\"bankReference\":\"B" + UUID.randomUUID().toString().replace("-", "").substring(0, 12).toUpperCase() + "\",\"amount\":" + amount + "}").andExpect(status().isOk());
        return db.one("SELECT id::text FROM orders WHERE order_no=?", String.class, orderNo);
    }

    private String redemptionStatus(String orderNo) { return db.one("SELECT r.status FROM coupon_redemptions r JOIN orders o ON o.id=r.order_id WHERE o.order_no=?", String.class, orderNo); }
    private int balanceOf(Shopper s) { return db.one("SELECT coalesce((SELECT balance FROM loyalty_accounts WHERE customer_id=?),0)", Integer.class, s.id()); }
    private long audience() throws Exception { return Long.parseLong(Api.json(api.get("/api/v1/admin/marketing/audience", manager).andExpect(status().isOk()).andReturn(), "$.optedInCustomers")); }

    // ---------------------------------------------------------------- coupons
    @Test void percentCouponWithCapDiscountsTheOrderAndFollowsPaymentThroughItsLifecycle() throws Exception {
        String token = product("100.00", 50);
        String c = code();
        coupon(c, "PERCENT", "10", ",\"minOrder\":200,\"maxDiscount\":30,\"perCustomerLimit\":1");
        var s = cartOf(token, 5);                                                      // 500.00 -> 10% = 50.00, capped at 30.00
        String reply = placePickup(s, "checkout " + c.toLowerCase());
        assertThat(reply).contains("Discount applied: Rs 30.00").contains("Items: Rs 470.00").contains("Total to pay: Rs 470.00");
        String no = s.latestOrderNo();
        assertThat(db.one("SELECT discount_total::text FROM orders WHERE order_no=?", String.class, no)).isEqualTo("30.00");
        assertThat(db.one("SELECT list_subtotal::text FROM orders WHERE order_no=?", String.class, no)).isEqualTo("500.00");
        assertThat(redemptionStatus(no)).isEqualTo("RESERVED");

        payAndConfirm(s, no, "470.00");                                               // the customer pays the discounted amount, and only that is accepted
        assertThat(redemptionStatus(no)).isEqualTo("CONFIRMED");
        assertThat(db.one("SELECT status FROM orders WHERE order_no=?", String.class, no)).isEqualTo("CONFIRMED");
    }

    @Test void theBooksSeeTheDiscountedSaleNotTheListPrice() throws Exception {
        String token = product("100.00", 50);
        String c = code();
        coupon(c, "FLAT", "50", ",\"minOrder\":200");
        var s = cartOf(token, 4);                                                      // 400.00 - 50.00 = 350.00
        placePickup(s, "checkout " + c.toLowerCase());
        String no = s.latestOrderNo();
        payAndConfirm(s, no, "350.00");
        // sales revenue credited (net of GST; goods are GST-exempt) is the discounted amount
        var sales = db.one("SELECT coalesce(sum(l.credit - l.debit),0)::text FROM ledger_lines l JOIN ledger_journals j ON j.id=l.journal_id JOIN payments p ON p.id=j.ref_id JOIN orders o ON o.id=p.order_id "
                + "WHERE l.account_code='4000' AND j.kind='RECEIPT' AND o.order_no=?", String.class, no);
        assertThat(new java.math.BigDecimal(sales)).isEqualByComparingTo("350.00");
    }

    @Test void aCouponIsReleasedWhenTheCustomerCancelsAndCanBeUsedAgain() throws Exception {
        String token = product("100.00", 50);
        String c = code();
        coupon(c, "FLAT", "20", ",\"minOrder\":100,\"perCustomerLimit\":1");
        var s = cartOf(token, 3);
        placePickup(s, "checkout " + c.toLowerCase());
        String no = s.latestOrderNo();
        assertThat(redemptionStatus(no)).isEqualTo("RESERVED");
        s.say("cancel");
        assertThat(db.one("SELECT status FROM orders WHERE order_no=?", String.class, no)).isEqualTo("CANCELLED");
        assertThat(redemptionStatus(no)).isEqualTo("RELEASED");
        s.say(3 + " " + token);
        assertThat(placePickup(s, "checkout " + c.toLowerCase())).contains("Discount applied: Rs 20.00");       // the single use came back
    }

    @Test void perCustomerAndTotalLimitsAreEnforced() throws Exception {
        String token = product("100.00", 80);
        String c = code(), once = code();
        coupon(c, "FLAT", "10", ",\"minOrder\":100,\"perCustomerLimit\":1");
        coupon(once, "FLAT", "10", ",\"minOrder\":100,\"perCustomerLimit\":5,\"totalLimit\":1");
        var a = cartOf(token, 2);
        placePickup(a, "checkout " + c.toLowerCase());
        a.say(2 + " " + token);
        a.say("checkout " + c.toLowerCase());
        a.say("1");
        assertThat(a.last()).contains("already used this coupon");
        assertThat(a.orders()).isEqualTo(1);

        var b = cartOf(token, 2);
        placePickup(b, "checkout " + once.toLowerCase());                              // takes the only use
        var d = cartOf(token, 2);
        d.say("checkout " + once.toLowerCase());
        d.say("1");
        assertThat(d.last()).contains("fully used");
        assertThat(d.orders()).isZero();
    }

    @Test void aSingleUseCouponCannotBeWonTwiceByConcurrentCheckouts() throws Exception {
        String token = product("100.00", 80);
        String c = code();
        coupon(c, "FLAT", "10", ",\"minOrder\":100,\"perCustomerLimit\":1,\"totalLimit\":1");
        List<Shopper> shoppers = new ArrayList<>();
        for (int i = 0; i < 4; i++) { var s = cartOf(token, 2); s.say("checkout " + c.toLowerCase()); shoppers.add(s); }
        var pool = Executors.newFixedThreadPool(4);
        try {
            var start = new CountDownLatch(1);
            List<Future<?>> fs = new ArrayList<>();
            for (var s : shoppers) fs.add(pool.submit(() -> { start.await(); s.say("1"); return null; }));
            start.countDown();
            for (var f : fs) f.get(60, TimeUnit.SECONDS);
        } finally { pool.shutdownNow(); }
        int redeemed = db.one("SELECT count(*) FROM coupon_redemptions r JOIN coupons c ON c.id=r.coupon_id WHERE c.code=?", Integer.class, c);
        assertThat(redeemed).isEqualTo(1);
        assertThat(shoppers.stream().filter(s -> s.orders() == 1).count()).isEqualTo(1);       // everyone else was refused, not given a full-price order by surprise
    }

    @Test void unknownExpiredAndSwitchedOffCodesAllGetTheSameAnswer() throws Exception {
        String token = product("100.00", 50);
        String off = code();
        String offId = coupon(off, "FLAT", "10", ",\"minOrder\":100");
        api.post("/api/v1/admin/coupons/" + offId + "/active", manager, "{\"active\":false}").andExpect(status().isOk());
        String unknown = code();
        for (String cc : new String[]{off, unknown}) {
            var s = cartOf(token, 2);
            s.say("checkout " + cc.toLowerCase());
            s.say("1");
            assertThat(s.last()).contains("not valid");
            assertThat(s.orders()).isZero();
        }
        clock.advance(Duration.ofDays(31));                                           // an expired coupon: same message
        try {
            String valid = code();
            // created before the jump so that it expires within it
            clock.advance(Duration.ofDays(-31));
            coupon(valid, "FLAT", "10", ",\"minOrder\":100");
            clock.advance(Duration.ofDays(31));
            var s = cartOf(token, 2);
            s.say("checkout " + valid.toLowerCase());
            s.say("1");
            assertThat(s.last()).contains("not valid");
        } finally { clock.advance(Duration.ofDays(-31)); }
    }

    @Test void minimumOrderAndFirstOrderOnlyRulesApply() throws Exception {
        String token = product("100.00", 80);
        String min = code(), first = code();
        coupon(min, "FLAT", "10", ",\"minOrder\":300");
        coupon(first, "FLAT", "10", ",\"minOrder\":100,\"firstOrderOnly\":true,\"perCustomerLimit\":5");
        var a = cartOf(token, 2);                                                      // 200 < 300
        a.say("checkout " + min.toLowerCase()); a.say("1");
        assertThat(a.last()).contains("at least Rs 300");

        var b = cartOf(token, 2);
        String no = placePickup(b, "checkout").contains("Order ") ? b.latestOrderNo() : null;
        payAndConfirm(b, no, "200.00");                                                // b is no longer a new customer
        b.say(2 + " " + token);
        b.say("checkout " + first.toLowerCase()); b.say("1");
        assertThat(b.last()).contains("first orders only");

        var n = cartOf(token, 2);
        assertThat(placePickup(n, "checkout " + first.toLowerCase())).contains("Discount applied: Rs 10.00");
    }

    @Test void percentAboveNinetyAndBadTermsAreRefusedAndTermsCannotBeEditedInTheDatabase() throws Exception {
        String base = "\"validFrom\":\"" + clock.instant().minus(Duration.ofHours(1)) + "\",\"validTo\":\"" + clock.instant().plus(Duration.ofDays(1)) + "\"";
        api.post("/api/v1/admin/coupons", manager, "{\"code\":\"" + code() + "\",\"kind\":\"PERCENT\",\"value\":95," + base + "}").andExpect(status().isBadRequest());
        api.post("/api/v1/admin/coupons", manager, "{\"code\":\"x!\",\"kind\":\"FLAT\",\"value\":5," + base + "}").andExpect(status().isBadRequest());
        api.post("/api/v1/admin/coupons", manager, "{\"code\":\"" + code() + "\",\"kind\":\"FLAT\",\"value\":-5," + base + "}").andExpect(status().isBadRequest());
        String c = code();
        coupon(c, "FLAT", "10", "");
        api.post("/api/v1/admin/coupons", manager, "{\"code\":\"" + c + "\",\"kind\":\"FLAT\",\"value\":10," + base + "}").andExpect(status().isConflict());            // duplicate code
        org.junit.jupiter.api.Assertions.assertThrows(Exception.class, () -> db.update("UPDATE coupons SET value = 90 WHERE code=?", c));                                  // promised terms are frozen
        org.junit.jupiter.api.Assertions.assertThrows(Exception.class, () -> db.update("DELETE FROM coupons WHERE code=?", c));
    }

    @Test void couponAdminIsLimitedToThoseWhoManageCouponsAndCreationNeedsFreshMfa() throws Exception {
        api.get("/api/v1/admin/coupons", orderStaff).andExpect(status().isForbidden());
        api.get("/api/v1/admin/coupons", support).andExpect(status().isForbidden());
        api.get("/api/v1/admin/coupons", manager).andExpect(status().isOk());
        api.post("/api/v1/admin/coupons", orderStaff, "{}").andExpect(status().isForbidden());
        String fresh = api.fullLogin(users.create("MANAGER", true));
        String body = "{\"code\":\"" + code() + "\",\"kind\":\"FLAT\",\"value\":5,\"validFrom\":\"" + clock.instant().minus(Duration.ofHours(1)) + "\",\"validTo\":\"" + clock.instant().plus(Duration.ofDays(1)) + "\"}";
        clock.advance(Duration.ofMinutes(11));                                          // MFA freshness window (10 min) lapsed
        try {
            api.post("/api/v1/admin/coupons", fresh, body).andExpect(status().isForbidden());
            api.post("/api/v1/admin/loyalty/customers/" + UUID.randomUUID() + "/adjust", fresh, "{\"points\":5,\"reason\":\"stale step-up\"}").andExpect(status().isForbidden());
        } finally { clock.advance(Duration.ofMinutes(-11)); }
    }

    // ---------------------------------------------------------------- loyalty
    @Test void pointsAreSpentRestoredAndEarnedWithAnImmutableLedger() throws Exception {
        String token = product("100.00", 80);
        var s = cartOf(token, 1);
        s.say("cart");                                                                  // creates the customer
        UUID cust = s.id();
        api.post("/api/v1/admin/loyalty/customers/" + cust + "/adjust", manager, "{\"points\":50,\"reason\":\"welcome bonus\"}").andExpect(status().isOk()).andExpect(jsonPath("$.balance").value(50));

        s.say("points");
        assertThat(s.last()).contains("50 points").contains("worth Rs 50");

        // order of 500: at most 20% = 100 may be paid with points; the customer has 50 -> uses 50
        s.say("clear");
        s.say(5 + " " + token);
        assertThat(placePickup(s, "checkout points")).contains("Discount applied: Rs 50.00").contains("Total to pay: Rs 450.00");
        String no = s.latestOrderNo();
        assertThat(balanceOf(s)).isZero();

        s.say("cancel");                                                                // order not completed: points come back
        assertThat(balanceOf(s)).isEqualTo(50);

        s.say(5 + " " + token);
        String second = placePickup(s, "checkout points");
        assertThat(second).as("second order reply").contains("placed");
        String no2 = s.latestOrderNo();
        assertThat(balanceOf(s)).isZero();
        String orderId = payAndConfirm(s, no2, "450.00");
        for (String to : new String[]{"PREPARING", "READY", "COMPLETED"}) api.post("/api/v1/admin/orders/" + orderId + "/status", orderStaff, "{\"to\":\"" + to + "\"}").andExpect(status().isNoContent());
        assertThat(balanceOf(s)).isEqualTo(4);                                          // 1 point per Rs 100 PAID for goods (450.00 -> 4)

        var view = api.get("/api/v1/admin/loyalty/customers/" + cust, manager).andExpect(status().isOk()).andReturn();
        assertThat(view.getResponse().getContentAsString()).contains("EARN").contains("REDEEM").contains("RESTORE").contains("ADJUST");
        assertThat(no).isNotEqualTo(no2);
        org.junit.jupiter.api.Assertions.assertThrows(Exception.class, () -> db.update("UPDATE loyalty_ledger SET points = 999 WHERE customer_id=?", cust));
        org.junit.jupiter.api.Assertions.assertThrows(Exception.class, () -> db.update("UPDATE loyalty_accounts SET balance = -1 WHERE customer_id=?", cust));      // the database refuses an overdraft
    }

    @Test void pointsAreEarnedOnlyOnceEvenIfAnOrderMovesOnAfterCompletion() throws Exception {
        String token = product("100.00", 80);
        var s = cartOf(token, 5);
        placePickup(s, "checkout");
        String no = s.latestOrderNo();
        String orderId = payAndConfirm(s, no, "500.00");
        for (String to : new String[]{"PREPARING", "READY", "COMPLETED"}) api.post("/api/v1/admin/orders/" + orderId + "/status", orderStaff, "{\"to\":\"" + to + "\"}").andExpect(status().isNoContent());
        assertThat(db.one("SELECT count(*) FROM loyalty_ledger WHERE order_id::text=? AND entry_type='EARN'", Integer.class, orderId)).isEqualTo(1);
        assertThat(balanceOf(s)).isEqualTo(5);
    }

    @Test void adjustmentsNeedAReasonAnAuthorisedUserAndCannotOverdraw() throws Exception {
        var s = new Shopper(); s.say("cart");
        String url = "/api/v1/admin/loyalty/customers/" + s.id() + "/adjust";
        api.post(url, manager, "{\"points\":10,\"reason\":\"x\"}").andExpect(status().isBadRequest());
        api.post(url, manager, "{\"points\":0,\"reason\":\"no change at all\"}").andExpect(status().isBadRequest());
        api.post(url, manager, "{\"points\":5000,\"reason\":\"far too generous\"}").andExpect(status().isBadRequest());
        api.post(url, orderStaff, "{\"points\":10,\"reason\":\"not allowed\"}").andExpect(status().isForbidden());
        api.post(url, manager, "{\"points\":10,\"reason\":\"goodwill gesture\"}").andExpect(status().isOk());
        api.post(url, manager, "{\"points\":-20,\"reason\":\"correcting an error\"}").andExpect(status().isConflict());
        assertThat(balanceOf(s)).isEqualTo(10);
        assertThat(db.one("SELECT count(*) FROM audit_logs WHERE action='LOYALTY_ADJUSTED' AND entity_id=?", Integer.class, s.id().toString())).isEqualTo(1);
    }

    // ---------------------------------------------------------------- marketing consent
    @Test void marketingConsentIsGivenOnlyByTheCustomerAndWithdrawnWithStop() throws Exception {
        var s = new Shopper(); s.say("cart");
        assertThat(db.one("SELECT marketing_consent FROM customers WHERE id=?", Boolean.class, s.id())).isFalse();          // never assumed
        long before = audience();
        s.say("subscribe");
        assertThat(s.last()).contains("occasional offers").contains("STOP");
        assertThat(db.one("SELECT marketing_consent FROM customers WHERE id=?", Boolean.class, s.id())).isTrue();
        assertThat(audience()).isEqualTo(before + 1);
        s.say("stop");
        assertThat(db.one("SELECT marketing_consent FROM customers WHERE id=?", Boolean.class, s.id())).isFalse();
        assertThat(db.one("SELECT count(*) FROM audit_logs WHERE entity_id=? AND action IN ('MARKETING_CONSENT_GRANTED','MARKETING_CONSENT_WITHDRAWN')", Integer.class, s.id().toString())).isEqualTo(2);
        api.get("/api/v1/admin/marketing/audience", manager).andExpect(jsonPath("$.sendingImplemented").value(false));
    }

    @Test void orderRiceStillSearchesTheCatalogueAndIsNotTakenForACouponCode() throws Exception {
        String token = product("10.00", 50);
        var s = new Shopper();
        s.say("order " + token);                                                        // "order <word>" is an item search, only "checkout <code>" carries a coupon
        assertThat(s.last()).doesNotContain("not valid").doesNotContain("Pick up");
    }
}
