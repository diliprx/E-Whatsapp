package com.freshmart.whatsapp;

import com.freshmart.customer.CustomerService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Sends queued messages. Claim (lease) -> send over HTTPS OUTSIDE any database transaction -> record the result. Transient errors back off;
 * permanent errors fail the message. WhatsApp only allows free-form text within 24 hours of the customer's last message, so older conversations fail
 * clearly instead of silently (an approved template is required, see docs).
 */
@Service
public class OutboxService {
    private static final Logger log = LoggerFactory.getLogger(OutboxService.class);
    static final Duration SESSION_WINDOW = Duration.ofHours(24);

    private final ConversationService store;
    private final WhatsAppClient client;
    private final CustomerService customers;
    private final WhatsAppProperties props;
    private final Clock clock;

    public OutboxService(ConversationService store, WhatsAppClient client, CustomerService customers, WhatsAppProperties props, Clock clock) {
        this.store = store; this.client = client; this.customers = customers; this.props = props; this.clock = clock;
    }

    /** @return number of messages handled (sent, retried or failed). Does nothing while sending is not configured. */
    public int dispatchDue(int limit) {
        if (!client.configured()) return 0;
        List<ConversationService.Due> due = store.claimDue(limit);
        for (ConversationService.Due d : due) {
            try {
                Instant last = store.lastInbound(d.conversationId());
                if (last == null || Duration.between(last, clock.instant()).compareTo(SESSION_WINDOW) > 0) { store.markFailed(d.id(), "OUTSIDE_24H_WINDOW_TEMPLATE_REQUIRED"); continue; }
                String to = customers.phoneForChannel(d.customerId());
                String wamid;
                if (Interactive.is(d.text())) {
                    try { wamid = client.sendInteractive(to, Interactive.specOf(d.text())); }
                    catch (WhatsAppClient.SendException e) {
                        if (e.retryable()) throw e;
                        wamid = client.sendText(to, Interactive.bodyOf(d.text()));                 // Meta refused the buttons (e.g. an old app): the readable text still goes out
                    }
                } else wamid = client.sendText(to, d.text());
                store.markSent(d.id(), wamid);
            } catch (WhatsAppClient.SendException e) {
                if (!e.retryable() || d.attempts() >= props.maxSendAttempts()) store.markFailed(d.id(), e.getMessage());
                else store.markRetry(d.id(), clock.instant().plus(Duration.ofSeconds(30L * (1L << Math.min(d.attempts(), 6)))), e.getMessage());
            } catch (RuntimeException e) {
                log.error("Unexpected error while sending a WhatsApp message; will retry after the lease expires", e);
            }
        }
        return due.size();
    }
}
