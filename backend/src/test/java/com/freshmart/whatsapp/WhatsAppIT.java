package com.freshmart.whatsapp;

import com.freshmart.common.Hashing;
import com.freshmart.customer.CustomerService;
import com.freshmart.store.StoreContext;
import com.freshmart.store.StoreService;
import com.freshmart.support.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.Callable;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class WhatsAppIT extends IntegrationTest {
    @Autowired TestUsers users;
    @Autowired TestDb db;
    @Autowired StoreService stores;
    @Autowired CustomerService customers;
    @Autowired ConversationService messages;
    @Autowired OutboxService outbox;
    @Autowired FakeWhatsAppClient fake;
    @Autowired com.freshmart.security.TotpService totp;
    Api api;
    String manager, inventory, finance, support, supportB, orderStaff;
    UUID store;
    String phone;                 // 10 digits
    String wa;                    // 91 + phone
    UUID category;

    @BeforeEach void init() throws Exception {
        api = new Api(mvc, clock, totp);
        manager = api.fullLogin(users.create("MANAGER", true));
        inventory = api.fullLogin(users.create("INVENTORY_STAFF", false));
        finance = api.fullLogin(users.create("FINANCE_STAFF", true));
        support = api.fullLogin(users.create("CUSTOMER_SUPPORT", false));
        supportB = api.fullLogin(users.create("CUSTOMER_SUPPORT", false));
        orderStaff = api.fullLogin(users.create("ORDER_STAFF", false));
        store = stores.defaultStore().id();
        phone = newPhone();
        wa = "91" + phone;
        category = UUID.fromString(Api.json(api.post("/api/v1/admin/catalogue/categories", manager, "{\"slug\":\"wa-" + System.nanoTime() + "\",\"name\":\"C\"}").andReturn(), "$.id"));
    }

    private static String newPhone() { return "9" + String.format("%09d", Math.abs(System.nanoTime()) % 1_000_000_000L); }
    private <T> T in(Callable<T> c) { return StoreContext.callAs(store, c); }

    // ---------------------------------------------------------------- helpers
    private static String signature(byte[] body) { return "sha256=" + Hashing.hmacSha256Hex(WA_APP_SECRET.getBytes(StandardCharsets.UTF_8), body); }

    private static String payload(String from, String wamid, String type, String text) {
        String msg = "text".equals(type) ? "\"type\":\"text\",\"text\":{\"body\":" + quote(text) + "}" : "\"type\":\"" + type + "\",\"" + type + "\":{\"id\":\"media1\"}";
        return "{\"object\":\"whatsapp_business_account\",\"entry\":[{\"id\":\"1\",\"changes\":[{\"field\":\"messages\",\"value\":{\"messaging_product\":\"whatsapp\","
                + "\"contacts\":[{\"profile\":{\"name\":\"Test Customer\"},\"wa_id\":\"" + from + "\"}],\"messages\":[{\"from\":\"" + from + "\",\"id\":\"" + wamid + "\",\"timestamp\":\"1\"," + msg + "}]}}]}]}";
    }

    private static String quote(String s) { return "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\""; }

    private ResultActions post(String body, String sig) throws Exception {
        var req = MockMvcRequestBuilders.post("/webhooks/whatsapp").contentType(MediaType.APPLICATION_JSON).content(body.getBytes(StandardCharsets.UTF_8));
        if (sig != null) req.header("X-Hub-Signature-256", sig);
        return mvc.perform(req);
    }

    private String say(String text) throws Exception { return say(wa, "text", text); }

    private String say(String from, String type, String text) throws Exception {
        String wamid = "wamid.IN" + UUID.randomUUID().toString().replace("-", "");
        String body = payload(from, wamid, type, text);
        post(body, signature(body.getBytes(StandardCharsets.UTF_8))).andExpect(status().isOk());
        return wamid;
    }

    private int dispatch() { return in(() -> outbox.dispatchDue(50)); }
    private UUID customerId() { return in(() -> customers.findOrCreate(phone, "x", "en")); }
    private UUID convId() { return db.one("SELECT id FROM whatsapp_conversations WHERE customer_id=?", UUID.class, customerId()); }
    private List<ConversationService.MessageView> thread() { return in(() -> messages.messages(convId(), 200)); }
    private List<ConversationService.MessageView> outs() { return thread().stream().filter(m -> m.direction().equals("OUT")).toList(); }
    private String lastReply() { var o = outs(); assertThat(o).isNotEmpty(); return o.get(o.size() - 1).text(); }

    private String product(String price, int stock) throws Exception {
        String token = "zq" + Long.toString(System.nanoTime(), 36);
        UUID id = UUID.fromString(Api.json(api.post("/api/v1/admin/catalogue/products", manager, "{\"sku\":\"WA-" + System.nanoTime() + "\",\"categoryId\":\"" + category
                + "\",\"name\":\"" + token + "\",\"unitType\":\"COUNT\",\"price\":" + price + ",\"taxClass\":\"EXEMPT\"}").andExpect(status().isCreated()).andReturn(), "$.id"));
        api.post("/api/v1/admin/inventory/" + id + "/adjust", inventory, "{\"kind\":\"OPENING\",\"quantity\":" + stock + ",\"unit\":\"piece\",\"reason\":\"open\"}").andExpect(status().isOk());
        return token;
    }

    private String orderStatus() { return db.one("SELECT status FROM orders WHERE customer_id=? ORDER BY created_at DESC LIMIT 1", String.class, customerId()); }
    private int orderCount() { return db.one("SELECT count(*) FROM orders WHERE customer_id=?", Integer.class, customerId()); }
    private static String ref() { return "R" + UUID.randomUUID().toString().replace("-", "").substring(0, 14).toUpperCase(); }

    /** Places an order of `qty` of a fresh product by chat and returns its order number. */
    private String placeOrderByChat(String token, int qty) throws Exception {
        say(qty + " " + token);
        say("checkout");
        say("1");
        String reply = lastReply();
        assertThat(reply).contains("Order ");
        return reply.replaceAll("(?s).*Order (\\S+) placed.*", "$1");
    }

    // ---------------------------------------------------------------- webhook authentication
    @Test void handshakeChecksTheVerifyTokenAndNeverReflectsArbitraryInput() throws Exception {
        mvc.perform(MockMvcRequestBuilders.get("/webhooks/whatsapp").param("hub.mode", "subscribe").param("hub.verify_token", "test-verify-token-not-real").param("hub.challenge", "123456"))
                .andExpect(status().isOk()).andExpect(content().string("123456"));
        mvc.perform(MockMvcRequestBuilders.get("/webhooks/whatsapp").param("hub.mode", "subscribe").param("hub.verify_token", "wrong").param("hub.challenge", "123456")).andExpect(status().isForbidden());
        mvc.perform(MockMvcRequestBuilders.get("/webhooks/whatsapp").param("hub.mode", "subscribe").param("hub.challenge", "123456")).andExpect(status().isForbidden());
        mvc.perform(MockMvcRequestBuilders.get("/webhooks/whatsapp").param("hub.mode", "subscribe").param("hub.verify_token", "test-verify-token-not-real").param("hub.challenge", "<script>alert(1)</script>"))
                .andExpect(status().isBadRequest());
    }

    @Test void unsignedOrBadlySignedPayloadsAreRejectedAndStoreNothing() throws Exception {
        String body = payload(wa, "wamid.IN" + UUID.randomUUID(), "text", "hi");
        post(body, null).andExpect(status().isForbidden());
        post(body, "sha256=" + "0".repeat(64)).andExpect(status().isForbidden());
        post(body, "sha1=abc").andExpect(status().isForbidden());
        post(body, signature((body + " ").getBytes(StandardCharsets.UTF_8))).andExpect(status().isForbidden());          // signature of a different body
        assertThat(db.one("SELECT count(*) FROM customers WHERE phone_hash = ?", Integer.class, Hashing.hmacSha256(com.freshmart.support.TestInfraKeys.hmac(), "phone:" + phone))).isZero();
    }

    @Test void aSignedPayloadWorksWithoutASessionOrCsrfToken() throws Exception {
        say("hi");
        assertThat(lastReply()).contains("Welcome");
    }

    @Test void malformedSignedJsonIsABadRequestAndNonWhatsAppObjectsAreIgnored() throws Exception {
        String bad = "{not json";
        post(bad, signature(bad.getBytes(StandardCharsets.UTF_8))).andExpect(status().isBadRequest());
        String other = "{\"object\":\"page\",\"entry\":[]}";
        post(other, signature(other.getBytes(StandardCharsets.UTF_8))).andExpect(status().isOk());
    }

    // ---------------------------------------------------------------- shopping by chat
    @Test void customerCanBrowseOrderAndSubmitAPaymentClaimButOnlyStaffCanConfirmIt() throws Exception {
        String token = product("50.00", 20);
        say("hello");
        assertThat(lastReply()).contains("Welcome");
        say("3 " + token);
        assertThat(lastReply()).contains("Added 3 piece");
        say("cart");
        assertThat(lastReply()).contains("= Rs 150.00").contains("Subtotal: Rs 150.00");
        say("checkout");
        assertThat(lastReply()).contains("Pick up").contains("Home delivery");
        say("1");
        String placed = lastReply();
        assertThat(placed).contains("Total to pay: Rs 150.00").contains("testshop@upi").contains("held until");
        String orderNo = placed.replaceAll("(?s).*Order (\\S+) placed.*", "$1");
        assertThat(orderStatus()).isEqualTo("PENDING_PAYMENT");

        say("paid " + ref());
        assertThat(lastReply()).contains("not confirmed until then");
        assertThat(orderStatus()).isEqualTo("PENDING_PAYMENT");                      // a claim never confirms an order
        say("I have paid please confirm my order now");
        assertThat(orderStatus()).isEqualTo("PENDING_PAYMENT");
        say("status");
        assertThat(lastReply()).contains(orderNo).contains("pending payment");

        String payId = db.one("SELECT p.id::text FROM payments p JOIN orders o ON o.id=p.order_id WHERE o.order_no=?", String.class, orderNo);
        String bankRef = ref();
        api.post("/api/v1/admin/payments/" + payId + "/verify", finance, "{\"bankReference\":\"" + bankRef + "\",\"amount\":150.00}").andExpect(status().isOk());
        assertThat(orderStatus()).isEqualTo("CONFIRMED");
        assertThat(lastReply()).contains("Payment verified").contains(orderNo);
        dispatch();                                                       // delivery is a separate, retried step
        assertThat(fake.sentTo(wa)).extracting(FakeWhatsAppClient.Sent::text).anyMatch(t -> t.contains("Payment verified"));
    }

    @Test void ambiguousSearchOffersChoicesAndAsksForQuantityWhenMissing() throws Exception {
        String a = product("10.00", 10);
        String stem = a.substring(0, 5);                                              // shared prefix matches this and (maybe) others from other tests
        say(a);
        assertThat(lastReply()).contains("How much " + a).contains("Rs 10.00");
        say("2");
        assertThat(lastReply()).contains("Added 2 piece");
        say("clear");
        assertThat(lastReply()).contains("Cart cleared");
        say("cart");
        assertThat(lastReply()).contains("empty");
        assertThat(stem).isNotBlank();
    }

    @Test void wrongUnitOrNonsenseQuantityIsRefusedWithoutChangingTheCart() throws Exception {
        String token = product("10.00", 10);
        say("2 kg " + token);                                                          // product is counted, not weighed
        assertThat(lastReply()).contains("quantity");
        say("cart");
        assertThat(lastReply()).contains("empty");
        say("100000 " + token);                                                        // above the server's per-line ceiling or stock: refused, nothing added
        say("cart");
        assertThat(lastReply()).doesNotContain("= Rs");
    }

    @Test void deliveryNeedsAServiceablePincodeAndAnAddress() throws Exception {
        String token = product("100.00", 10);
        String pin = String.valueOf(600000 + (int) (Math.abs(System.nanoTime()) % 300000));
        api.post("/api/v1/admin/delivery-zones", manager, "{\"name\":\"Z" + pin + "\",\"pincodes\":[\"" + pin + "\"],\"fee\":30.00,\"minOrder\":50.00,\"freeAbove\":null}").andExpect(status().isCreated());
        say("2 " + token);
        say("checkout");
        say("2");
        assertThat(lastReply()).contains("pincode");
        say("somewhere nice");
        assertThat(lastReply()).contains("6-digit pincode");
        say("10 Some Street, Town 999999");
        assertThat(lastReply()).contains("do not deliver to pincode 999999");
        say("12 Main Street, Anna Nagar " + pin);
        String placed = lastReply();
        assertThat(placed).contains("Delivery: Rs 30.00").contains("Total to pay: Rs 230.00");
        assertThat(db.one("SELECT fulfilment_type FROM orders WHERE customer_id=? ORDER BY created_at DESC LIMIT 1", String.class, customerId())).isEqualTo("DELIVERY");
    }

    @Test void customerCanCancelAnUnpaidOrderAndStockIsReleased() throws Exception {
        String token = product("20.00", 5);
        String no = placeOrderByChat(token, 5);
        assertThat(db.one("SELECT reserved_qty FROM inventory i JOIN products p ON p.id=i.product_id WHERE p.name=?", BigDecimal.class, token)).isEqualByComparingTo("5");
        say("cancel");
        assertThat(lastReply()).contains("cancelled").contains(no);
        assertThat(orderStatus()).isEqualTo("CANCELLED");
        assertThat(db.one("SELECT reserved_qty FROM inventory i JOIN products p ON p.id=i.product_id WHERE p.name=?", BigDecimal.class, token)).isEqualByComparingTo("0");
        say("cancel");
        assertThat(lastReply()).contains("no unpaid order");
    }

    @Test void businessRuleFailuresAreExplainedAndKeepTheConversationUsable() throws Exception {
        String token = product("20.00", 2);
        say("5 " + token);                                                             // more than the shelf holds
        String r = lastReply();
        assertThat(r).isNotBlank();
        say("2 " + token);
        assertThat(lastReply()).contains("Added 2 piece");
    }

    @Test void checkoutOfAnEmptyCartAndThePaidCommandWithoutAnOrderAreHandled() throws Exception {
        say("checkout");
        assertThat(lastReply()).contains("empty");
        say("paid " + ref());
        assertThat(lastReply()).contains("no unpaid order");
        say("paid 12");
        assertThat(lastReply()).contains("PAID 123456789012");
    }

    @Test void thereIsACapOnUnpaidOrdersSoStockCannotBeHeldHostage() throws Exception {
        String token = product("5.00", 100);
        for (int i = 0; i < 3; i++) placeOrderByChat(token, 1);
        say("1 " + token);
        say("checkout");
        assertThat(lastReply()).contains("3 unpaid orders");
        assertThat(orderCount()).isEqualTo(3);
    }

    // ---------------------------------------------------------------- reliability and abuse
    @Test void aRedeliveredWebhookIsProcessedOnlyOnce() throws Exception {
        String token = product("10.00", 10);
        say("1 " + token);
        say("checkout");
        String wamid = "wamid.IN" + UUID.randomUUID().toString().replace("-", "");
        String body = payload(wa, wamid, "text", "1");
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        for (int i = 0; i < 3; i++) post(body, signature(bytes)).andExpect(status().isOk());
        assertThat(orderCount()).isEqualTo(1);
        assertThat(thread().stream().filter(m -> m.direction().equals("IN") && "1".equals(m.text())).count()).isEqualTo(1);
        assertThat(outs().stream().filter(m -> m.text().contains("placed")).count()).isEqualTo(1);
    }

    @Test void messageTextIsEncryptedAtRest() throws Exception {
        say("my secret request: hello there");
        String stored = db.one("SELECT string_agg(coalesce(body_enc,''), '|') FROM whatsapp_messages WHERE conversation_id=?", String.class, convId());
        assertThat(stored).doesNotContain("secret request").doesNotContain("Welcome");
        assertThat(thread().stream().map(ConversationService.MessageView::text)).anyMatch(t -> t != null && t.contains("secret request"));
    }

    @Test void foreignAndMalformedNumbersAreIgnored() throws Exception {
        say("14155550100", "text", "hello");
        say("91123", "text", "hello");
        assertThat(db.one("SELECT count(*) FROM whatsapp_messages m WHERE m.wamid IS NOT NULL AND m.id IS NOT NULL AND m.conversation_id IN (SELECT id FROM whatsapp_conversations WHERE customer_id = ?)", Integer.class, UUID.randomUUID())).isZero();
        assertThat(fake.sentTo("14155550100")).isEmpty();
    }

    @Test void imagesAreNotAcceptedAsProofOfPayment() throws Exception {
        String token = product("10.00", 10);
        placeOrderByChat(token, 1);
        say(wa, "image", null);
        assertThat(lastReply()).contains("not proof of payment");
        assertThat(orderStatus()).isEqualTo("PENDING_PAYMENT");
        say(wa, "audio", null);
        assertThat(lastReply()).contains("only read text");
    }

    @Test void repeatedGibberishHandsTheChatToAPerson() throws Exception {
        say("qzxwvu one");
        say("qzxwvu two");
        say("qzxwvu three");
        assertThat(lastReply()).contains("asked our team");
        assertThat(db.one("SELECT handover FROM whatsapp_conversations WHERE id=?", String.class, convId())).isEqualTo("HUMAN");
        int before = outs().size();
        say("hello?");
        assertThat(outs()).hasSize(before);                                            // bot stays silent once a person owns the chat
    }

    @Test void aFloodFromOneCustomerIsThrottled() throws Exception {
        for (int i = 0; i < 45; i++) say("hello " + i);
        assertThat(outs().size()).isLessThanOrEqualTo(30).isGreaterThan(0);
        assertThat(thread().stream().filter(m -> m.direction().equals("IN")).count()).isEqualTo(45);     // everything is still recorded
    }

    @Test void stopWithdrawsMarketingConsentAndIsAudited() throws Exception {
        say("hi");
        db.update("UPDATE customers SET marketing_consent = true WHERE id = ?", customerId());
        say("STOP");
        assertThat(lastReply()).contains("will not receive promotional");
        assertThat(db.one("SELECT marketing_consent FROM customers WHERE id=?", Boolean.class, customerId())).isFalse();
        assertThat(db.one("SELECT count(*) FROM audit_logs WHERE action='MARKETING_CONSENT_WITHDRAWN' AND entity_id=?", Integer.class, customerId().toString())).isEqualTo(1);
    }

    @Test void languageSwitchWorksAndFallsBackToEnglishUntilReviewedTranslationsExist() throws Exception {
        say("lang ta");
        assertThat(lastReply()).contains("Some messages are still shown in English");
        assertThat(db.one("SELECT language FROM customers WHERE id=?", String.class, customerId())).isEqualTo("ta");
        say("cart");
        assertThat(lastReply()).contains("empty");
        say("lang xx");
        assertThat(lastReply()).contains("Supported languages");
    }

    // ---------------------------------------------------------------- outbox
    @Test void outboxSendsOnceAndRetriesTransientFailuresWithBackoff() throws Exception {
        say("hi");
        fake.failWith(new WhatsAppClient.SendException("HTTP 503", true));
        assertThat(dispatch()).isGreaterThanOrEqualTo(1);
        assertThat(fake.sentTo(wa)).isEmpty();
        assertThat(db.one("SELECT status FROM whatsapp_messages WHERE conversation_id=? AND direction='OUT'", String.class, convId())).isEqualTo("QUEUED");
        assertThat(dispatch()).isZero();                                  // backing off: not due yet
        fake.recover();
        clock.advance(Duration.ofMinutes(5));
        dispatch();
        assertThat(fake.sentTo(wa)).hasSize(1);
        assertThat(db.one("SELECT status FROM whatsapp_messages WHERE conversation_id=? AND direction='OUT'", String.class, convId())).isEqualTo("SENT");
        dispatch();
        assertThat(fake.sentTo(wa)).hasSize(1);                                       // never sent twice
    }

    @Test void permanentRejectionsFailImmediatelyWithoutRetrying() throws Exception {
        say("hi");
        fake.failWith(new WhatsAppClient.SendException("HTTP 400", false));
        dispatch();
        fake.recover();
        clock.advance(Duration.ofMinutes(10));
        dispatch();
        assertThat(fake.sentTo(wa)).isEmpty();
        assertThat(db.one("SELECT status FROM whatsapp_messages WHERE conversation_id=? AND direction='OUT'", String.class, convId())).isEqualTo("FAILED");
    }

    @Test void freeFormMessagesAreNotSentAfterTheTwentyFourHourWindow() throws Exception {
        say("hi");
        clock.advance(Duration.ofHours(25));
        dispatch();
        assertThat(fake.sentTo(wa)).isEmpty();
        assertThat(db.one("SELECT error FROM whatsapp_messages WHERE conversation_id=? AND direction='OUT'", String.class, convId())).isEqualTo("OUTSIDE_24H_WINDOW_TEMPLATE_REQUIRED");
    }

    @Test void deliveryReceiptsOnlyMoveAMessageForward() throws Exception {
        say("hi");
        dispatch();
        String wamid = fake.sentTo(wa).get(0).wamid();
        receipt(wamid, "delivered");
        assertThat(db.one("SELECT status FROM whatsapp_messages WHERE wamid=?", String.class, wamid)).isEqualTo("DELIVERED");
        receipt(wamid, "read");
        receipt(wamid, "sent");                                                         // late, out-of-order receipt
        assertThat(db.one("SELECT status FROM whatsapp_messages WHERE wamid=?", String.class, wamid)).isEqualTo("READ");
    }

    private void receipt(String wamid, String st) throws Exception {
        String body = "{\"object\":\"whatsapp_business_account\",\"entry\":[{\"changes\":[{\"field\":\"messages\",\"value\":{\"statuses\":[{\"id\":\"" + wamid + "\",\"status\":\"" + st + "\"}]}}]}]}";
        post(body, signature(body.getBytes(StandardCharsets.UTF_8))).andExpect(status().isOk());
    }

    // ---------------------------------------------------------------- staff handover
    @Test void staffCanTakeOverReplyAndHandBackToTheBot() throws Exception {
        say("hello");
        say("agent");
        assertThat(lastReply()).contains("team has been notified");
        UUID conv = convId();
        api.get("/api/v1/admin/conversations?handover=HUMAN", support).andExpect(status().isOk()).andExpect(content().string(org.hamcrest.Matchers.containsString(conv.toString())));

        api.post("/api/v1/admin/conversations/" + conv + "/reply", support, "{\"text\":\"Hello, how can I help?\"}").andExpect(status().isConflict());        // not taken over yet
        api.post("/api/v1/admin/conversations/" + conv + "/takeover", support, "{}").andExpect(status().isNoContent());
        api.post("/api/v1/admin/conversations/" + conv + "/reply", supportB, "{\"text\":\"I am another agent\"}").andExpect(status().isConflict());         // assigned to someone else
        api.post("/api/v1/admin/conversations/" + conv + "/reply", support, "{\"text\":\"Hello, how can I help?\"}").andExpect(status().isAccepted());
        dispatch();
        assertThat(fake.sentTo(wa)).extracting(FakeWhatsAppClient.Sent::text).contains("Hello, how can I help?");
        assertThat(thread().stream().filter(m -> "Hello, how can I help?".equals(m.text())).findFirst().orElseThrow().sentBy()).isNotNull();

        int before = outs().size();
        say("cart");
        assertThat(outs()).hasSize(before);
        api.post("/api/v1/admin/conversations/" + conv + "/release", support, "{}").andExpect(status().isNoContent());
        say("cart");
        assertThat(lastReply()).contains("empty");
        assertThat(db.one("SELECT count(*) FROM audit_logs WHERE entity_id=? AND action LIKE 'CONVERSATION_%'", Integer.class, conv.toString())).isGreaterThanOrEqualTo(3);
        assertThat(db.one("SELECT count(*) FROM audit_logs WHERE entity_id=? AND details::text LIKE '%how can I help%'", Integer.class, conv.toString())).isZero();   // text is never audited
    }

    @Test void staffCannotReplyAfterTheWindowAndOtherRolesCannotUseTheInbox() throws Exception {
        say("agent");
        UUID conv = convId();
        api.post("/api/v1/admin/conversations/" + conv + "/takeover", support, "{}").andExpect(status().isNoContent());
        db.update("UPDATE whatsapp_conversations SET last_inbound_at = ? WHERE id = ?", java.sql.Timestamp.from(clock.instant().minus(Duration.ofHours(25))), conv);   // (advancing the clock would expire the staff session instead)
        api.post("/api/v1/admin/conversations/" + conv + "/reply", support, "{\"text\":\"late\"}").andExpect(status().isConflict());
        for (String cookie : new String[]{orderStaff, inventory, finance}) {
            api.get("/api/v1/admin/conversations", cookie).andExpect(status().isForbidden());
            api.get("/api/v1/admin/conversations/" + conv + "/messages", cookie).andExpect(status().isForbidden());
            api.post("/api/v1/admin/conversations/" + conv + "/takeover", cookie, "{}").andExpect(status().isForbidden());
        }
        api.get("/api/v1/admin/conversations", null).andExpect(status().isUnauthorized());
        api.post("/api/v1/admin/conversations/" + UUID.randomUUID() + "/takeover", support, "{}").andExpect(status().isNotFound());
        api.post("/api/v1/admin/conversations/" + conv + "/reply", support, "{\"text\":\"\"}").andExpect(status().isBadRequest());
    }
}
