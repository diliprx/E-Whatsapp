package com.freshmart.privacy;

import com.freshmart.catalogue.Unit;
import com.freshmart.customer.CustomerService;
import com.freshmart.orders.CartService;
import com.freshmart.orders.OrderService;
import com.freshmart.security.TotpService;
import com.freshmart.store.StoreContext;
import com.freshmart.store.StoreService;
import com.freshmart.support.*;
import com.freshmart.whatsapp.ConversationService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.MvcResult;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.UUID;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class PrivacyIT extends IntegrationTest {
    @Autowired TestUsers users;
    @Autowired TotpService totp;
    @Autowired TestDb db;
    @Autowired StoreService stores;
    @Autowired CustomerService customers;
    @Autowired CartService carts;
    @Autowired OrderService orders;
    @Autowired ConversationService conversations;
    @Autowired RetentionJob retention;
    Api api;
    String owner, manager;
    UUID store, category;
    String phone;

    @BeforeEach void init() throws Exception {
        api = new Api(mvc, clock, totp);
        owner = api.fullLogin(users.create("OWNER", true));
        manager = api.fullLogin(users.create("MANAGER", true));
        store = stores.defaultStore().id();
        phone = "9" + String.format("%09d", System.nanoTime() % 1_000_000_000L);
        MvcResult c = api.post("/api/v1/admin/catalogue/categories", manager, "{\"slug\":\"pv-" + System.nanoTime() + "\",\"name\":\"C\"}").andReturn();
        category = UUID.fromString(Api.json(c, "$.id"));
    }

    private <T> T in(Supplier<T> s) { return StoreContext.callAs(store, s::get); }
    private void inV(Runnable r) { StoreContext.runAs(store, r); }

    /** A delivery order for the customer, still unpaid (an "open" order). */
    private OrderService.OrderView deliveryOrder(UUID customer) throws Exception {
        String pin = "6" + String.format("%05d", System.nanoTime() % 100000);
        api.post("/api/v1/admin/delivery-zones", manager, "{\"name\":\"Z" + System.nanoTime() + "\",\"pincodes\":[\"" + pin + "\"],\"fee\":20}").andExpect(status().isCreated());
        MvcResult r = api.post("/api/v1/admin/catalogue/products", manager, "{\"sku\":\"PV-" + System.nanoTime() + "\",\"categoryId\":\"" + category + "\",\"name\":\"Item\",\"unitType\":\"COUNT\",\"price\":50,\"taxClass\":\"EXEMPT\"}").andExpect(status().isCreated()).andReturn();
        UUID p = UUID.fromString(Api.json(r, "$.id"));
        String inv = api.fullLogin(users.create("INVENTORY_STAFF", false));
        api.post("/api/v1/admin/inventory/" + p + "/adjust", inv, "{\"kind\":\"OPENING\",\"quantity\":20,\"unit\":\"piece\",\"reason\":\"open\"}").andExpect(status().isOk());
        UUID addr = in(() -> customers.addAddress(customer, "Home", "12, Gandhi Street, Chennai", pin));
        inV(() -> carts.setQuantity(customer, p, new BigDecimal("1"), Unit.PIECE));
        return in(() -> orders.checkout(customer, "DELIVERY", addr, "idem-" + UUID.randomUUID()));
    }

    private UUID customerWithChat() {
        UUID cust = in(() -> customers.findOrCreate(phone, "Priya Nair", "ta"));
        inV(() -> { var conv = conversations.lockConversation(cust); conversations.insertInbound(conv.id(), "wamid." + UUID.randomUUID(), "text", "hello, my name is Priya"); });
        return cust;
    }

    @Test void exportGivesTheOwnerEverythingWeHoldAndIsAudited() throws Exception {
        UUID cust = customerWithChat();
        MvcResult r = api.get("/api/v1/admin/customers/" + cust + "/export", owner).andExpect(status().isOk()).andReturn();
        assertThat(Api.json(r, "$.phone")).isEqualTo(phone);
        assertThat(Api.json(r, "$.name")).isEqualTo("Priya Nair");
        assertThat(r.getResponse().getContentAsString()).contains("hello, my name is Priya");
        assertThat(db.one("SELECT count(*) FROM audit_logs WHERE action='CUSTOMER_DATA_EXPORTED' AND entity_id=?", Long.class, cust.toString())).isEqualTo(1L);
        assertThat(db.one("SELECT count(*) FROM audit_logs WHERE entity_id=? AND details::text LIKE ?", Long.class, cust.toString(), "%" + phone + "%")).isZero();   // the audit entry holds counts, not the data
    }

    @Test void onlyTheOwnerMayExportOrEraseAndItNeedsAFreshCode() throws Exception {
        UUID cust = customerWithChat();
        api.get("/api/v1/admin/customers/" + cust + "/export", manager).andExpect(status().isForbidden());
        api.post("/api/v1/admin/customers/" + cust + "/erase", manager, "{\"reason\":\"asked\",\"confirm\":\"ERASE\"}").andExpect(status().isForbidden());
        clock.advance(Duration.ofMinutes(11));                                                           // the owner's last code is now too old
        api.post("/api/v1/admin/customers/" + cust + "/erase", owner, "{\"reason\":\"asked\",\"confirm\":\"ERASE\"}").andExpect(status().isForbidden());
        assertThat(db.one("SELECT erased_at IS NULL FROM customers WHERE id=?", Boolean.class, cust)).isTrue();
    }

    @Test void erasureNeedsTheTypedConfirmationAndAReason() throws Exception {
        UUID cust = customerWithChat();
        api.post("/api/v1/admin/customers/" + cust + "/erase", owner, "{\"reason\":\"asked\",\"confirm\":\"yes\"}").andExpect(status().isBadRequest());
        api.post("/api/v1/admin/customers/" + cust + "/erase", owner, "{\"reason\":\"\",\"confirm\":\"ERASE\"}").andExpect(status().isBadRequest());
        assertThat(db.one("SELECT erased_at IS NULL FROM customers WHERE id=?", Boolean.class, cust)).isTrue();
    }

    @Test void erasureIsRefusedWhileAnOrderIsInProgressThenWipesThePerson() throws Exception {
        UUID cust = customerWithChat();
        var order = deliveryOrder(cust);
        api.post("/api/v1/admin/customers/" + cust + "/erase", owner, "{\"reason\":\"asked\",\"confirm\":\"ERASE\"}").andExpect(status().isConflict());
        assertThat(db.one("SELECT erased_at IS NULL FROM customers WHERE id=?", Boolean.class, cust)).isTrue();

        api.post("/api/v1/admin/orders/" + order.id() + "/cancel", manager, "{\"reason\":\"customer asked\"}").andExpect(status().isNoContent());
        api.post("/api/v1/admin/customers/" + cust + "/erase", owner, "{\"reason\":\"Customer wrote to us asking for deletion\",\"confirm\":\"ERASE\"}").andExpect(status().isNoContent());

        var c = db.row("SELECT phone_enc, name_enc, marketing_consent, status, erased_at FROM customers WHERE id=?", cust);
        assertThat(c.get("phone_enc")).isEqualTo("ERASED");
        assertThat(c.get("name_enc")).isNull();
        assertThat(c.get("status")).isEqualTo("BLOCKED");
        assertThat(c.get("erased_at")).isNotNull();
        assertThat(db.one("SELECT address_enc FROM orders WHERE id=?", String.class, order.id())).isEqualTo("ERASED");          // the order itself remains
        assertThat(db.one("SELECT total FROM orders WHERE id=?", BigDecimal.class, order.id())).isEqualByComparingTo("70.00");   // ...with its money untouched
        assertThat(db.one("SELECT count(*) FROM customer_addresses WHERE customer_id=? AND (address_enc <> 'ERASED' OR NOT removed)", Long.class, cust)).isZero();
        assertThat(db.one("SELECT count(*) FROM whatsapp_messages m JOIN whatsapp_conversations w ON w.id=m.conversation_id WHERE w.customer_id=? AND m.body_enc <> 'ERASED'", Long.class, cust)).isZero();
        assertThat(db.one("SELECT count(*) FROM audit_logs WHERE action='CUSTOMER_ERASED' AND entity_id=?", Long.class, cust.toString())).isEqualTo(1L);
        assertThat(db.one("SELECT count(*) FROM audit_logs WHERE details::text LIKE ?", Long.class, "%" + phone + "%")).isZero();

        // staff screens cope with erased data, and a second erase is refused
        assertThat(in(() -> customers.list(store, null, 0, 100)).stream().filter(v -> v.id().equals(cust)).findFirst().orElseThrow().maskedPhone()).isEqualTo("(erased)");
        assertThat(in(() -> orders.get(store, order.id())).deliveryAddress()).contains("erased");
        api.post("/api/v1/admin/customers/" + cust + "/erase", owner, "{\"reason\":\"again\",\"confirm\":\"ERASE\"}").andExpect(status().isConflict());
        api.get("/api/v1/admin/customers/" + cust + "/export", owner).andExpect(status().isConflict());
    }

    @Test void theSameNumberAfterErasureIsABrandNewCustomer() throws Exception {
        UUID cust = customerWithChat();
        api.post("/api/v1/admin/customers/" + cust + "/erase", owner, "{\"reason\":\"asked\",\"confirm\":\"ERASE\"}").andExpect(status().isNoContent());
        UUID again = in(() -> customers.findOrCreate(phone, null, "en"));
        assertThat(again).isNotEqualTo(cust);
        assertThat(in(() -> customers.phone(again))).isEqualTo(phone);
    }

    @Test void retentionRemovesOnlyOldChatText() throws Exception {
        UUID cust = customerWithChat();
        UUID conv = in(() -> conversations.conversationOfCustomer(cust)).orElseThrow();
        inV(() -> conversations.insertInbound(conv, "wamid." + UUID.randomUUID(), "text", "recent message"));
        db.update("UPDATE whatsapp_messages SET created_at = created_at - interval '400 days' WHERE conversation_id=? AND body_enc <> 'ERASED' AND id = (SELECT id FROM whatsapp_messages WHERE conversation_id=? ORDER BY seq LIMIT 1)", conv, conv);
        retention.runOnce();
        assertThat(db.one("SELECT count(*) FROM whatsapp_messages WHERE conversation_id=? AND body_enc = 'ERASED'", Long.class, conv)).isEqualTo(1L);
        assertThat(db.one("SELECT count(*) FROM whatsapp_messages WHERE conversation_id=? AND body_enc <> 'ERASED'", Long.class, conv)).isEqualTo(1L);
        assertThat(in(() -> conversations.messages(conv, 10)).stream().map(ConversationService.MessageView::text)).contains("(removed)", "recent message");
    }
}
