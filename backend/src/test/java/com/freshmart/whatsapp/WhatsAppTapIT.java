package com.freshmart.whatsapp;

import com.freshmart.common.Hashing;
import com.freshmart.customer.CustomerService;
import com.freshmart.store.StoreContext;
import com.freshmart.store.StoreService;
import com.freshmart.support.*;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.Callable;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Shopping entirely by tapping (buttons and lists) and delivery priced from a shared location pin. Everything goes through the signed webhook, like Meta would. */
class WhatsAppTapIT extends IntegrationTest {
    private static final double SHOP_LAT = 13.0827, SHOP_LON = 80.2707, KM_PER_DEG = 111.1949;

    @Autowired TestUsers users;
    @Autowired TestDb db;
    @Autowired StoreService stores;
    @Autowired CustomerService customers;
    @Autowired OutboxService outbox;
    @Autowired ConversationService conversations;
    @Autowired FakeWhatsAppClient fake;
    @Autowired com.freshmart.security.TotpService totp;
    Api api;
    String manager, inventory;
    UUID store, category;
    String phone, wa;
    final List<UUID> products = new ArrayList<>();

    @BeforeEach void init() throws Exception {
        api = new Api(mvc, clock, totp);
        manager = api.fullLogin(users.create("MANAGER", true));
        inventory = api.fullLogin(users.create("INVENTORY_STAFF", false));
        store = stores.defaultStore().id();
        phone = "9" + String.format("%09d", Math.abs(System.nanoTime()) % 1_000_000_000L);
        wa = "91" + phone;
        category = UUID.fromString(Api.json(api.post("/api/v1/admin/catalogue/categories", manager, "{\"slug\":\"tap-" + System.nanoTime() + "\",\"name\":\"Tap Vegetables\"}").andReturn(), "$.id"));
    }

    @AfterEach void drain() { in(() -> outbox.dispatchDue(200)); }       // queued replies of this test must not leak into other test classes

    private <T> T in(Callable<T> c) { return StoreContext.callAs(store, c); }

    // ------------------------------------------------------------------ webhook helpers
    private String envelope(String wamid, String message) {
        return "{\"object\":\"whatsapp_business_account\",\"entry\":[{\"id\":\"1\",\"changes\":[{\"field\":\"messages\",\"value\":{\"messaging_product\":\"whatsapp\","
                + "\"contacts\":[{\"profile\":{\"name\":\"Tap Customer\"},\"wa_id\":\"" + wa + "\"}],\"messages\":[{\"from\":\"" + wa + "\",\"id\":\"" + wamid + "\",\"timestamp\":\"1\"," + message + "}]}}]}]}";
    }

    private void send(String message) throws Exception {
        String body = envelope("wamid.IN" + UUID.randomUUID().toString().replace("-", ""), message);
        mvc.perform(MockMvcRequestBuilders.post("/webhooks/whatsapp").contentType(MediaType.APPLICATION_JSON).content(body.getBytes(StandardCharsets.UTF_8))
                .header("X-Hub-Signature-256", "sha256=" + Hashing.hmacSha256Hex(WA_APP_SECRET.getBytes(StandardCharsets.UTF_8), body.getBytes(StandardCharsets.UTF_8)))).andExpect(status().isOk());
        in(() -> outbox.dispatchDue(200));                        // frozen test clock: replies queued together have no order, so send after every message
    }

    private void text(String t) throws Exception { send("\"type\":\"text\",\"text\":{\"body\":\"" + t + "\"}"); }
    private void tapList(String id) throws Exception { send("\"type\":\"interactive\",\"interactive\":{\"type\":\"list_reply\",\"list_reply\":{\"id\":\"" + id + "\",\"title\":\"x\"}}"); }
    private void tapButton(String id) throws Exception { send("\"type\":\"interactive\",\"interactive\":{\"type\":\"button_reply\",\"button_reply\":{\"id\":\"" + id + "\",\"title\":\"x\"}}"); }
    private void pin(double lat, double lon) throws Exception { send("\"type\":\"location\",\"location\":{\"latitude\":" + lat + ",\"longitude\":" + lon + ",\"name\":\"ignore me\"}"); }
    private static double northKm(double km) { return SHOP_LAT + km / KM_PER_DEG; }

    /** What Meta would receive for the latest reply (the structured form for buttons and lists). */
    private String lastSent() {
        in(() -> outbox.dispatchDue(200));
        var s = fake.sentTo(wa);
        assertThat(s).isNotEmpty();
        return s.get(s.size() - 1).text();
    }

    private UUID weightProduct(String name, String price) throws Exception {
        UUID id = UUID.fromString(Api.json(api.post("/api/v1/admin/catalogue/products", manager, "{\"sku\":\"TP-" + System.nanoTime() + "\",\"categoryId\":\"" + category
                + "\",\"name\":\"" + name + "\",\"unitType\":\"WEIGHT\",\"price\":" + price + ",\"taxClass\":\"EXEMPT\"}").andExpect(status().isCreated()).andReturn(), "$.id"));
        api.post("/api/v1/admin/inventory/" + id + "/adjust", inventory, "{\"kind\":\"OPENING\",\"quantity\":100,\"unit\":\"kg\",\"reason\":\"open\"}").andExpect(status().isOk());
        products.add(id);
        return id;
    }

    private UUID customerId() { return in(() -> customers.findOrCreate(phone, "x", "en")); }
    private BigDecimal cartQtyBase(UUID product) {
        return db.one("SELECT COALESCE(SUM(ci.quantity),0) FROM cart_items ci JOIN carts c ON c.id=ci.cart_id WHERE c.customer_id=? AND ci.product_id=?", BigDecimal.class, customerId(), product);
    }
    private int orders() { return db.one("SELECT count(*) FROM orders WHERE customer_id=?", Integer.class, customerId()); }
    private Map<String, Object> latestOrder() { return db.row("SELECT fulfilment_type, subtotal, delivery_fee, total, delivery_distance_km, delivery_pincode, address_enc FROM orders WHERE customer_id=? ORDER BY order_no DESC LIMIT 1", customerId()); }

    // ------------------------------------------------------------------ tests
    @Test void aCustomerCanOrderWithoutTypingAnything() throws Exception {
        UUID tomato = weightProduct("Tap Tomato", "40.00");
        tapButton("m:menu");
        assertThat(lastSent()).contains("[interactive]").contains("My cart");           // category buttons or list, plus the cart

        tapList("c:" + category + ":0");
        String items = lastSent();
        assertThat(items).contains("\"type\":\"list\"").contains("p:" + tomato).contains("Rs 40.00 per kg");

        tapList("p:" + tomato);
        String qty = lastSent();
        assertThat(qty).contains("q:" + tomato + ":0").contains("250 g").contains("Rs 10.00")      // 250 g of a Rs 40/kg item
                .contains("1 kg").contains("Rs 40.00").contains("5 kg").contains("Rs 200.00");

        tapList("q:" + tomato + ":3");                                                  // "1 kg"
        assertThat(cartQtyBase(tomato)).isEqualByComparingTo("1000");
        assertThat(lastSent()).contains("Added 1 kg").contains("m:cart").contains("m:checkout");

        tapList("q:" + tomato + ":5");                                                  // + "2 kg": quantities add up in the cart
        assertThat(cartQtyBase(tomato)).isEqualByComparingTo("3000");

        tapButton("m:checkout");
        assertThat(lastSent()).contains("f:pickup").contains("f:delivery");
        tapButton("f:pickup");
        assertThat(orders()).isEqualTo(1);
        var o = latestOrder();
        assertThat(o.get("fulfilment_type")).isEqualTo("PICKUP");
        assertThat((BigDecimal) o.get("total")).isEqualByComparingTo("120.00");           // 3 kg x Rs 40, priced by the server
    }

    @Test void longCategoriesArePagedWithAMoreRow() throws Exception {
        for (int i = 1; i <= 11; i++) weightProduct(String.format("Tap Item %02d", i), "10.00");
        tapList("c:" + category + ":0");
        String page0 = lastSent();
        assertThat(page0).contains("Tap Item 01").contains("Tap Item 09").doesNotContain("Tap Item 10").contains("c:" + category + ":1");
        tapList("c:" + category + ":1");
        String page1 = lastSent();
        assertThat(page1).contains("Tap Item 10").contains("Tap Item 11").doesNotContain("c:" + category + ":2");
    }

    @Test void forgedOrStaleTapsChangeNothingAndJustShowTheMenu() throws Exception {
        UUID tomato = weightProduct("Tap Forged", "40.00");
        for (String bad : List.of("q:" + tomato + ":99", "q:" + tomato + ":-1", "q:" + tomato + ":1.5", "p:not-a-uuid", "q:" + UUID.randomUUID() + ":0", "c:" + UUID.randomUUID() + ":0",
                "c:" + category + ":-5", "c:" + category + ":99999", "zz:1", "", "m:", "f:place:extra")) {
            tapList(bad);
            assertThat(cartQtyBase(tomato)).as(bad).isEqualByComparingTo("0");
        }
        assertThat(orders()).isZero();
        tapButton("f:pickup");                                                            // checkout buttons tapped with an empty cart
        assertThat(orders()).isZero();
    }

    @Test void deliveryWithinThreeKmIsFreeAndRecordsTheMeasuredDistance() throws Exception {
        UUID tomato = weightProduct("Tap Near", "40.00");
        tapList("q:" + tomato + ":3");
        tapButton("m:checkout");
        tapButton("f:delivery");
        assertThat(lastSent()).contains("location_request_message").contains("free within 3 km").contains("Rs 10").contains("up to 10 km");
        pin(northKm(2.0), SHOP_LON);
        String quote = lastSent();
        assertThat(quote).contains("f:place").contains("Delivery fee: FREE").containsPattern("Distance from the shop: (1\\.99|2\\.00|2\\.01) km");
        tapButton("f:place");
        var o = latestOrder();
        assertThat(o.get("fulfilment_type")).isEqualTo("DELIVERY");
        assertThat((BigDecimal) o.get("delivery_fee")).isEqualByComparingTo("0");
        assertThat((BigDecimal) o.get("total")).isEqualByComparingTo("40.00");
        assertThat((BigDecimal) o.get("delivery_distance_km")).isBetween(new BigDecimal("1.99"), new BigDecimal("2.01"));
        assertThat(o.get("delivery_pincode")).isNull();
        // the pin and the address are encrypted at rest
        assertThat((String) o.get("address_enc")).doesNotContain("maps.google").doesNotContain(String.valueOf(SHOP_LON));
        assertThat(db.one("SELECT geo_enc FROM customer_addresses WHERE customer_id=? ORDER BY created_at DESC LIMIT 1", String.class, customerId())).doesNotContain(String.valueOf(SHOP_LON));
    }

    @Test void deliveryBeyondThreeKmCostsTenRupeesPerStartedKm() throws Exception {
        UUID tomato = weightProduct("Tap Far", "40.00");
        tapList("q:" + tomato + ":3");
        tapButton("m:checkout");
        tapButton("f:delivery");
        pin(northKm(5.5), SHOP_LON);                                                      // 5.5 km: 2.5 km over -> 3 started km -> Rs 30
        assertThat(lastSent()).contains("Delivery fee: Rs 30.00");
        tapButton("f:place");
        var o = latestOrder();
        assertThat((BigDecimal) o.get("delivery_fee")).isEqualByComparingTo("30.00");
        assertThat((BigDecimal) o.get("total")).isEqualByComparingTo("70.00");            // Rs 40 goods + Rs 30 delivery
    }

    @Test void aPinBeyondTheRadiusOrWithBadCoordinatesIsRefusedAndNothingIsOrdered() throws Exception {
        UUID tomato = weightProduct("Tap Out", "40.00");
        tapList("q:" + tomato + ":3");
        tapButton("m:checkout");
        tapButton("f:delivery");
        pin(northKm(12.0), SHOP_LON);
        assertThat(lastSent()).contains("more than 10 km");
        pin(0, 0);
        assertThat(lastSent()).contains("could not read");
        pin(95, 10);
        assertThat(lastSent()).contains("could not read");
        tapButton("f:place");                                                             // no valid pin was ever accepted: told to share again, then shown the location button
        var sent = fake.sentTo(wa);
        assertThat(sent.get(sent.size() - 2).text()).contains("share your delivery location again");
        assertThat(sent.get(sent.size() - 1).text()).contains("location_request_message");
        assertThat(orders()).isZero();
        pin(northKm(1.0), SHOP_LON);                                                      // a later valid pin still works
        assertThat(lastSent()).contains("f:place");
    }

    @Test void aLocationSentOutOfTheBlueDoesNotStartAnOrder() throws Exception {
        pin(northKm(1.0), SHOP_LON);
        assertThat(lastSent()).contains("choose Checkout");
        assertThat(orders()).isZero();
    }

    @Test void aLandmarkTypedAfterThePinReachesTheDeliveryAddressAsPlainText() throws Exception {
        UUID tomato = weightProduct("Tap Note", "40.00");
        tapList("q:" + tomato + ":3");
        tapButton("m:checkout");
        tapButton("f:delivery");
        pin(northKm(1.0), SHOP_LON);
        text("Gate 2, near the temple <b>x</b>");
        assertThat(lastSent()).contains("Noted: Gate 2").contains("f:place");
        tapButton("f:place");
        UUID addr = db.one("SELECT id FROM customer_addresses WHERE customer_id=? ORDER BY created_at DESC LIMIT 1", UUID.class, customerId());
        String text = in(() -> customers.address(customerId(), addr)).address();
        assertThat(text).contains("maps.google.com/?q=").contains("Note: Gate 2, near the temple");
    }

    @Test void cancellingAtTheConfirmationStepKeepsTheCartAndOrdersNothing() throws Exception {
        UUID tomato = weightProduct("Tap Cancel", "40.00");
        tapList("q:" + tomato + ":3");
        tapButton("m:checkout");
        tapButton("f:delivery");
        pin(northKm(1.0), SHOP_LON);
        tapButton("f:cancel");
        assertThat(orders()).isZero();
        assertThat(cartQtyBase(tomato)).isEqualByComparingTo("1000");
    }

    @Test void theStaffInboxShowsReadableTextNotTheInteractiveStructure() throws Exception {
        UUID tomato = weightProduct("Tap Inbox", "40.00");
        tapList("q:" + tomato + ":3");
        in(() -> outbox.dispatchDue(200));
        UUID conv = db.one("SELECT id FROM whatsapp_conversations WHERE customer_id=?", UUID.class, customerId());
        var thread = in(() -> conversations.messages(conv, 50));
        assertThat(thread.stream().map(ConversationService.MessageView::text).filter(Objects::nonNull)).noneMatch(t -> t.contains("\"type\":\"button\""));
    }
}
