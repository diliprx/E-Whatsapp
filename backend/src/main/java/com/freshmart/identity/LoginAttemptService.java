package com.freshmart.identity;

import com.freshmart.common.AppProperties;
import com.freshmart.common.Hashing;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.Base64;
import java.util.UUID;

/** Failed-attempt bookkeeping. Recorded in its own transaction so it persists even when the request fails. */
@Service
public class LoginAttemptService {
    private final JdbcClient jdbc;
    private final AppProperties props;
    private final Clock clock;
    private final byte[] hmacKey;

    public LoginAttemptService(JdbcClient jdbc, AppProperties props, Clock clock) {
        this.jdbc = jdbc;
        this.props = props;
        this.clock = clock;
        this.hmacKey = Base64.getDecoder().decode(props.security().hmacKey().trim());
        if (hmacKey.length < 32) throw new IllegalStateException("app.security.hmac-key must be >= 32 bytes (base64)");
    }

    public byte[] emailHash(String normalizedEmail) { return Hashing.hmacSha256(hmacKey, normalizedEmail); }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void record(UUID storeId, String normalizedEmail, String ip, String outcome) {
        jdbc.sql("INSERT INTO login_attempts(store_id, email_hash, ip, outcome, created_at) VALUES (:s,:h,:ip,:o,:at)")
                .param("s", storeId).param("h", emailHash(normalizedEmail)).param("ip", ip).param("o", outcome).param("at", Timestamp.from(clock.instant())).update();
    }

    /** Counts credential/MFA failures only (THROTTLED rows are excluded so lockout cannot be extended indefinitely). */
    @Transactional(readOnly = true)
    public boolean isThrottled(UUID storeId, String normalizedEmail) {
        Instant since = clock.instant().minus(props.security().loginFailureWindow());
        long n = jdbc.sql("SELECT count(*) FROM login_attempts WHERE store_id=:s AND email_hash=:h AND created_at > :since " +
                        "AND outcome IN ('BAD_CREDENTIALS','MFA_BAD_CODE')")
                .param("s", storeId).param("h", emailHash(normalizedEmail)).param("since", Timestamp.from(since))
                .query(Long.class).single();
        return n >= props.security().loginMaxFailures();
    }
}
