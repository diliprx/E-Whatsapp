package com.freshmart.audit;

import com.freshmart.common.RequestIdFilter;
import com.freshmart.store.StoreContext;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Writes tamper-evident audit rows. Joins the caller's transaction (REQUIRED) so the business change and its audit
 * record commit or roll back together. Sequence number, hash chain and timestamp are assigned by a database trigger.
 * Secrets are stripped from {@code details} defensively; callers must still never pass them.
 */
@Service
public class AuditService {
    private static final Set<String> SENSITIVE = Set.of("password", "passwd", "token", "secret", "otp", "totp",
            "recovery", "authorization", "cookie", "pin", "cvv", "hash");
    private final JdbcClient jdbc;
    private final ObjectMapper mapper;

    public AuditService(JdbcClient jdbc, ObjectMapper mapper) {
        this.jdbc = jdbc;
        this.mapper = mapper;
    }

    @Transactional(propagation = Propagation.REQUIRED)
    public void record(UUID actorUserId, String actorLabel, String action, String entityType, String entityId,
                       Map<String, ?> details) {
        UUID store = StoreContext.require();
        jdbc.sql("""
                INSERT INTO audit_logs(store_id, actor_user_id, actor_label, action, entity_type, entity_id, details, request_id, row_hash)
                VALUES (:store, :actor, :label, :action, :etype, :eid, CAST(:details AS jsonb), :rid, '\\x00'::bytea)
                """)
                .param("store", store).param("actor", actorUserId).param("label", actorLabel)
                .param("action", action).param("etype", entityType).param("eid", entityId)
                .param("details", mapper.writeValueAsString(redact(details)))
                .param("rid", RequestIdFilter.current())
                .update();
    }

    static Map<String, Object> redact(Map<String, ?> in) {
        Map<String, Object> out = new LinkedHashMap<>();
        if (in == null) return out;
        in.forEach((k, v) -> {
            String lk = k.toLowerCase(Locale.ROOT);
            out.put(k, SENSITIVE.stream().anyMatch(lk::contains) ? "[REDACTED]" : v);
        });
        return out;
    }
}
