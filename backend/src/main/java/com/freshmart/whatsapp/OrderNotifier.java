package com.freshmart.whatsapp;

import com.freshmart.customer.CustomerService;
import com.freshmart.orders.OrderStatus;
import com.freshmart.orders.OrderStatusChanged;
import com.freshmart.store.TenantRunner;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

import java.util.Set;

/** Tells the customer when their order moves (after the order change has committed). Only service messages about the customer's own order are sent. */
@Component
public class OrderNotifier {
    private static final Logger log = LoggerFactory.getLogger(OrderNotifier.class);
    private static final Set<OrderStatus> NOTIFY = Set.of(OrderStatus.CONFIRMED, OrderStatus.PREPARING, OrderStatus.READY, OrderStatus.OUT_FOR_DELIVERY, OrderStatus.DELIVERY_FAILED,
            OrderStatus.DELIVERED, OrderStatus.COMPLETED, OrderStatus.CANCELLED, OrderStatus.EXPIRED);
    private final TenantRunner tenants;
    private final ConversationService store;
    private final CustomerService customers;
    private final Msg msg;

    public OrderNotifier(TenantRunner tenants, ConversationService store, CustomerService customers, Msg msg) { this.tenants = tenants; this.store = store; this.customers = customers; this.msg = msg; }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void on(OrderStatusChanged e) {
        if (!NOTIFY.contains(e.to())) return;
        try {
            tenants.runInStore(e.storeId(), () -> {
                var conv = store.conversationOfCustomer(e.customerId());
                if (conv.isEmpty()) return;                                   // customer never used WhatsApp (e.g. staff-created order)
                String lang = customers.language(e.customerId());
                String fulfil = e.to() == OrderStatus.READY && "PICKUP".equals(e.fulfilmentType()) ? " for pickup" : "";
                store.enqueue(conv.get(), msg.get(lang, "n_" + e.to().name(), "no", e.orderNo(), "fulfil", fulfil), null);
            });
        } catch (RuntimeException ex) {
            log.error("Could not queue an order notification", ex);        // never break the order flow because a chat message failed
        }
    }
}
