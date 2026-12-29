package com.freshmart.whatsapp;

import com.freshmart.store.TenantScheduler;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "app.whatsapp.outbox-job-enabled", havingValue = "true", matchIfMissing = true)
public class OutboxJob {
    private static final Logger log = LoggerFactory.getLogger(OutboxJob.class);
    private final OutboxService outbox;
    private final TenantScheduler tenants;

    public OutboxJob(OutboxService outbox, TenantScheduler tenants) { this.outbox = outbox; this.tenants = tenants; }

    @Scheduled(fixedDelayString = "${app.whatsapp.outbox-interval-ms:2000}", initialDelayString = "${app.whatsapp.outbox-interval-ms:2000}")
    public void run() {
        tenants.forEachActiveStore(store -> {
            try { outbox.dispatchDue(25); } catch (RuntimeException e) { log.error("Outbox dispatch failed; will retry", e); }
        });
    }
}
