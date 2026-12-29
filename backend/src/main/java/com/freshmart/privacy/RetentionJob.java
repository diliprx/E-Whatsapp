package com.freshmart.privacy;

import com.freshmart.store.TenantScheduler;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Duration;

/** Daily: chat text older than the retention period (default 365 days) is replaced by a marker. The period is the shop's policy decision; set RETENTION_MESSAGE_DAYS. */
@Component
@ConditionalOnProperty(name = "app.retention.enabled", havingValue = "true", matchIfMissing = true)
public class RetentionJob {
    private static final Logger log = LoggerFactory.getLogger(RetentionJob.class);
    private final PrivacyService privacy;
    private final TenantScheduler tenants;
    private final Duration keep;

    public RetentionJob(PrivacyService privacy, TenantScheduler tenants, @Value("${app.retention.message-days:365}") int days) {
        if (days < 30) throw new IllegalStateException("app.retention.message-days must be at least 30");
        this.privacy = privacy; this.tenants = tenants; this.keep = Duration.ofDays(days);
    }

    @Scheduled(fixedDelayString = "${app.retention.interval-ms:3600000}", initialDelayString = "${app.retention.interval-ms:3600000}")
    public void run() { runOnce(); }

    public int runOnce() {
        int[] total = {0};
        tenants.forEachActiveStore(store -> {
            try {
                int n;
                do { n = privacy.scrubOldMessages(keep, 500); total[0] += n; } while (n == 500);
            } catch (RuntimeException e) { log.error("Message retention failed; will retry", e); }
        });
        if (total[0] > 0) log.info("Retention: removed the text of {} old chat message(s)", total[0]);
        return total[0];
    }
}
