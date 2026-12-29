package com.freshmart.privacy;

import com.freshmart.audit.AuditService;
import com.freshmart.common.ApiException;
import com.freshmart.common.Hashing;
import com.freshmart.identity.AdminPrincipal;
import com.freshmart.security.FieldCipher;
import com.freshmart.store.StoreContext;
import com.freshmart.whatsapp.ConversationService;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.*;

/**
 * A customer's rights over their own data (DPDP): a copy of it, and erasure.
 * Erasure removes the PERSON, not the books: orders, payments and ledger entries stay (the shop must keep its accounts),
 * but the phone number, name, addresses, map pins, delivery addresses on orders and chat text are replaced by a marker.
 * It is irreversible, so it is refused while the customer still has something in progress.
 */
@Service
public class PrivacyService {
    private static final List<String> OPEN_ORDER_STATES = List.of("PENDING_PAYMENT", "CONFIRMED", "PREPARING", "READY", "OUT_FOR_DELIVERY", "DELIVERY_FAILED");
    private final JdbcClient jdbc;
    private final FieldCipher cipher;
    private final AuditService audit;
    private final Clock clock;
    private final ConversationService conversations;

    public PrivacyService(JdbcClient jdbc, FieldCipher cipher, AuditService audit, Clock clock, ConversationService conversations) {
        this.jdbc = jdbc; this.cipher = cipher; this.audit = audit; this.clock = clock; this.conversations = conversations;
    }

    public record Export(String customerId, String phone, String name, String language, boolean marketingConsent, String status, Instant createdAt,
                         List<Map<String, Object>> addresses, List<Map<String, Object>> orders, List<Map<String, Object>> messages) {}

    @Transactional                                   // not read-only: every export is written to the audit log
    public Export export(AdminPrincipal p, UUID customerId) {
        UUID store = StoreContext.require();
        var c = jdbc.sql("SELECT phone_enc, name_enc, language, marketing_consent, status, created_at, erased_at FROM customers WHERE store_id=:s AND id=:id")
                .param("s", store).param("id", customerId).query().listOfRows().stream().findFirst().orElseThrow(() -> ApiException.notFound("Customer"));
        if (c.get("erased_at") != null) throw ApiException.conflict("CUSTOMER_ERASED", "This customer's data has already been erased");
        String phone = cipher.decrypt((String) c.get("phone_enc"), "customer.phone:" + customerId);
        String name = c.get("name_enc") == null ? null : cipher.decrypt((String) c.get("name_enc"), "customer.name:" + customerId);

        List<Map<String, Object>> addresses = new ArrayList<>();
        jdbc.sql("SELECT id, label, address_enc, pincode, geo_enc FROM customer_addresses WHERE store_id=:s AND customer_id=:c AND NOT removed ORDER BY created_at")
                .param("s", store).param("c", customerId).query((rs, i) -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("label", rs.getString(2)); m.put("address", cipher.decrypt(rs.getString(3), "customer.address:" + rs.getObject(1))); m.put("pincode", rs.getString(4));
                    if (rs.getString(5) != null) m.put("mapPin", cipher.decrypt(rs.getString(5), "customer.geo:" + rs.getObject(1)));
                    addresses.add(m); return 0;
                }).list();
        List<Map<String, Object>> orders = jdbc.sql("SELECT order_no, status, fulfilment_type, total, created_at FROM orders WHERE store_id=:s AND customer_id=:c ORDER BY created_at DESC LIMIT 1000")
                .param("s", store).param("c", customerId).query((rs, i) -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("orderNo", rs.getString(1)); m.put("status", rs.getString(2)); m.put("fulfilment", rs.getString(3)); m.put("total", rs.getBigDecimal(4)); m.put("placedAt", rs.getTimestamp(5).toInstant());
                    return m;
                }).list();
        List<Map<String, Object>> messages = new ArrayList<>();
        conversations.conversationOfCustomer(customerId).ifPresent(conv -> {
            for (var m : conversations.messages(conv, 200)) {
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("direction", m.direction()); row.put("at", m.createdAt()); row.put("text", m.text());
                messages.add(row);
            }
        });
        audit.record(p.userId(), p.email(), "CUSTOMER_DATA_EXPORTED", "customer", customerId.toString(), Map.of("addresses", addresses.size(), "orders", orders.size(), "messages", messages.size()));
        return new Export(customerId.toString(), phone, name, (String) c.get("language"), (Boolean) c.get("marketing_consent"), (String) c.get("status"),
                ((Timestamp) c.get("created_at")).toInstant(), addresses, orders, messages);
    }

    /** Irreversible. Refused while the customer has an open order or an unfinished refund. Nothing personal goes into the audit entry. */
    @Transactional
    public void erase(AdminPrincipal p, UUID customerId, String reason) {
        if (reason == null || reason.trim().length() < 3 || reason.length() > 300) throw ApiException.badRequest("REASON_REQUIRED", "A reason (3-300 characters) is required");
        UUID store = StoreContext.require();
        boolean already = jdbc.sql("SELECT erased_at IS NOT NULL FROM customers WHERE store_id=:s AND id=:id FOR UPDATE").param("s", store).param("id", customerId)
                .query(Boolean.class).optional().orElseThrow(() -> ApiException.notFound("Customer"));
        if (already) throw ApiException.conflict("CUSTOMER_ERASED", "This customer's data has already been erased");

        long open = jdbc.sql("SELECT count(*) FROM orders WHERE store_id=:s AND customer_id=:c AND status = ANY(CAST(:st AS text[]))")
                .param("s", store).param("c", customerId).param("st", OPEN_ORDER_STATES.toArray(new String[0])).query(Long.class).single();
        if (open > 0) throw ApiException.conflict("CUSTOMER_HAS_OPEN_ORDERS", "This customer has an order in progress. Finish or cancel it first.");
        long refunds = jdbc.sql("SELECT count(*) FROM refunds r JOIN orders o ON o.id = r.order_id AND o.store_id = r.store_id WHERE r.store_id=:s AND o.customer_id=:c AND r.status IN ('REQUESTED','APPROVED')")
                .param("s", store).param("c", customerId).query(Long.class).single();
        if (refunds > 0) throw ApiException.conflict("CUSTOMER_HAS_OPEN_REFUND", "A refund for this customer is not finished yet.");

        Timestamp now = Timestamp.from(clock.instant());
        // The phone hash is replaced with a random value so the same number can never be matched to this row again; a later message from it is a new customer.
        jdbc.sql("UPDATE customers SET phone_hash=:h, phone_enc=:e, name_enc=NULL, marketing_consent=false, status='BLOCKED', erased_at=:now WHERE store_id=:s AND id=:id")
                .param("h", Hashing.sha256("erased:" + UUID.randomUUID())).param("e", FieldCipher.ERASED).param("now", now).param("s", store).param("id", customerId).update();
        int addresses = jdbc.sql("UPDATE customer_addresses SET address_enc=:e, geo_enc=NULL, label=NULL, removed=true WHERE store_id=:s AND customer_id=:c")
                .param("e", FieldCipher.ERASED).param("s", store).param("c", customerId).update();
        int orders = jdbc.sql("UPDATE orders SET address_enc=:e WHERE store_id=:s AND customer_id=:c AND address_enc IS NOT NULL AND address_enc <> :e")
                .param("e", FieldCipher.ERASED).param("s", store).param("c", customerId).update();
        int messages = jdbc.sql("""
                UPDATE whatsapp_messages SET body_enc=:e, status = CASE WHEN status='QUEUED' THEN 'FAILED' ELSE status END, error = CASE WHEN status='QUEUED' THEN 'customer erased' ELSE error END
                WHERE store_id=:s AND body_enc IS NOT NULL AND conversation_id IN (SELECT id FROM whatsapp_conversations WHERE store_id=:s AND customer_id=:c)""")
                .param("e", FieldCipher.ERASED).param("s", store).param("c", customerId).update();
        jdbc.sql("UPDATE whatsapp_conversations SET context='{}'::jsonb, state='IDLE', handover='BOT' WHERE store_id=:s AND customer_id=:c").param("s", store).param("c", customerId).update();
        jdbc.sql("DELETE FROM carts WHERE store_id=:s AND customer_id=:c").param("s", store).param("c", customerId).update();
        audit.record(p.userId(), p.email(), "CUSTOMER_ERASED", "customer", customerId.toString(),
                Map.of("reason", reason.trim(), "addresses", addresses, "orders", orders, "messages", messages));
    }

    /** Retention: chat text older than the limit is replaced by the marker. Orders and money records are not touched here. */
    @Transactional
    public int scrubOldMessages(Duration keep, int limit) {
        UUID store = StoreContext.require();
        Timestamp cutoff = Timestamp.from(clock.instant().minus(keep));
        return jdbc.sql("""
                UPDATE whatsapp_messages SET body_enc=:e WHERE id IN (
                    SELECT id FROM whatsapp_messages WHERE store_id=:s AND body_enc IS NOT NULL AND body_enc <> :e AND status <> 'QUEUED' AND created_at < :cut ORDER BY created_at LIMIT :l)""")
                .param("e", FieldCipher.ERASED).param("s", store).param("cut", cutoff).param("l", limit).update();
    }
}
