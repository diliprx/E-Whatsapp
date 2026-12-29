package com.freshmart.orders;

import com.freshmart.store.TenantScheduler;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "app.inventory.expiry-job-enabled", havingValue = "true", matchIfMissing = true)
public class OrderExpiryJob {
    private static final Logger log = LoggerFactory.getLogger(OrderExpiryJob.class);
    private final OrderService orders;
    private final TenantScheduler tenants;

    public OrderExpiryJob(OrderService orders, TenantScheduler tenants) { this.orders = orders; this.tenants = tenants; }

    @Scheduled(fixedDelayString = "${app.inventory.expiry-interval-ms:30000}", initialDelayString = "${app.inventory.expiry-interval-ms:30000}")
    public void run() {
        tenants.forEachActiveStore(store -> {
            try {
                int n = orders.expireDue(100);
                if (n > 0) log.info("Expired {} unpaid order(s)", n);
            } catch (RuntimeException e) {
                log.error("Order expiry failed; will retry", e);
            }
        });
    }
}
