package com.freshmart.inventory;

import com.freshmart.store.TenantScheduler;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Releases stock held by abandoned checkouts. Failures are logged and retried on the next tick. */
@Component
@ConditionalOnProperty(name = "app.inventory.expiry-job-enabled", havingValue = "true", matchIfMissing = true)
public class ReservationExpiryJob {
    private static final Logger log = LoggerFactory.getLogger(ReservationExpiryJob.class);
    private final ReservationService reservations;
    private final TenantScheduler tenants;

    public ReservationExpiryJob(ReservationService reservations, TenantScheduler tenants) { this.reservations = reservations; this.tenants = tenants; }

    @Scheduled(fixedDelayString = "${app.inventory.expiry-interval-ms:30000}", initialDelayString = "${app.inventory.expiry-interval-ms:30000}")
    public void run() {
        tenants.forEachActiveStore(store -> {
            try {
                int n = reservations.expireDue(200);
                if (n > 0) log.info("Released {} expired reservation(s)", n);
            } catch (RuntimeException e) {
                log.error("Reservation expiry failed for a store; will retry", e);
            }
        });
    }
}
