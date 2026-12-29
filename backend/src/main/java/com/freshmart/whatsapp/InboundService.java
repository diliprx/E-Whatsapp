package com.freshmart.whatsapp;

import com.freshmart.common.ApiException;
import com.freshmart.customer.CustomerService;
import com.freshmart.security.RateLimiter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.util.HashMap;
import java.util.UUID;

/**
 * Handles one inbound customer message. The normal path is ONE atomic transaction: dedupe, store (encrypted), run the conversation, queue the replies.
 * If a business rule refuses the request (out of stock, below minimum...), that transaction is rolled back completely (no half-applied cart or order) and a
 * second small transaction stores the inbound message and queues the explanation. An unexpected failure rolls everything back and returns an error, so Meta's
 * retry is safe: the message id is the idempotency key.
 */
@Service
public class InboundService {
    private static final Logger log = LoggerFactory.getLogger(InboundService.class);
    private final CustomerService customers;
    private final ConversationService store;
    private final ConversationEngine engine;
    private final RateLimiter limiter;
    private final WhatsAppProperties props;
    private final TransactionTemplate tx;

    public InboundService(CustomerService customers, ConversationService store, ConversationEngine engine, RateLimiter limiter, WhatsAppProperties props, PlatformTransactionManager tm) {
        this.customers = customers; this.store = store; this.engine = engine; this.limiter = limiter; this.props = props; this.tx = new TransactionTemplate(tm);
    }

    public void message(String waId, String profileName, String wamid, String type, String text) {
        if (wamid == null || wamid.isBlank() || wamid.length() > 200) return;
        String phone;
        try { phone = CustomerService.normalizePhone(waId); }
        catch (RuntimeException e) { log.info("Ignoring message from a non-Indian or malformed number"); return; }     // India-only shop; foreign numbers get no reply
        String kind = type == null ? "unknown" : type.substring(0, Math.min(type.length(), 30));
        try {
            tx.executeWithoutResult(s -> process(phone, profileName, wamid, kind, text));
        } catch (ApiException refused) {
            tx.executeWithoutResult(s -> recordRefusal(phone, profileName, wamid, kind, text, refused));
        }
    }

    private void process(String phone, String name, String wamid, String type, String text) {
        UUID customer = customers.findOrCreate(phone, name, "en");
        ConversationService.Conv conv = store.lockConversation(customer);
        if (!store.insertInbound(conv.id(), wamid, type, text)) return;                                              // duplicate delivery
        if (!limiter.tryAcquire("wa:" + customer, props.messagesPerMinute(), Duration.ofMinutes(1))) { log.warn("WhatsApp rate limit hit for a customer"); return; }
        if ("HUMAN".equals(conv.handover())) return;                                                                // a person owns this chat; the bot stays silent
        var r = engine.handle(conv, type, text, wamid);
        store.save(conv, r.state(), r.ctx(), r.handover(), conv.assignedTo(), r.unknownCount());
        for (String reply : r.replies()) store.enqueue(conv.id(), reply, null);
    }

    private void recordRefusal(String phone, String name, String wamid, String type, String text, ApiException refused) {
        UUID customer = customers.findOrCreate(phone, name, "en");
        ConversationService.Conv conv = store.lockConversation(customer);
        if (!store.insertInbound(conv.id(), wamid, type, text)) return;
        var r = engine.failure(conv, refused);
        store.save(conv, "IDLE", new HashMap<>(), conv.handover(), conv.assignedTo(), conv.unknownCount());
        for (String reply : r.replies()) store.enqueue(conv.id(), reply, null);
    }

    public void status(String wamid, String status) { store.applyStatus(wamid, status); }
}
