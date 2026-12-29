package com.freshmart.audit;

import com.freshmart.store.StoreContext;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/** Read-only, keyset-paginated views. Limit is capped; RLS plus an explicit store_id filter (defence in depth). */
@RestController
@RequestMapping("/api/v1/admin")
public class AuditQueryController {
    private static final int MAX_LIMIT = 100;
    private final JdbcClient jdbc;

    public AuditQueryController(JdbcClient jdbc) { this.jdbc = jdbc; }

    @GetMapping("/audit-logs")
    @PreAuthorize("hasAuthority('AUDIT_VIEW')")
    @Transactional(readOnly = true)
    public List<Map<String, Object>> auditLogs(@RequestParam(required = false) Long beforeSeq,
                                               @RequestParam(defaultValue = "50") int limit) {
        int lim = Math.max(1, Math.min(limit, MAX_LIMIT));
        return jdbc.sql("""
                SELECT seq, occurred_at, actor_user_id, actor_label, action, entity_type, entity_id, details::text AS details, request_id
                FROM audit_logs WHERE store_id = :store AND (CAST(:before AS bigint) IS NULL OR seq < :before)
                ORDER BY seq DESC LIMIT :lim
                """)
                .param("store", StoreContext.require()).param("before", beforeSeq).param("lim", lim)
                .query().listOfRows();
    }

    @GetMapping("/security-events")
    @PreAuthorize("hasAuthority('SECURITY_EVENT_VIEW')")
    @Transactional(readOnly = true)
    public List<Map<String, Object>> securityEvents(@RequestParam(required = false) java.time.Instant before,
                                                    @RequestParam(defaultValue = "50") int limit) {
        int lim = Math.max(1, Math.min(limit, MAX_LIMIT));
        return jdbc.sql("""
                SELECT id, occurred_at, event_type, severity, actor_user_id, ip, details::text AS details, request_id
                FROM security_events WHERE store_id = :store AND (CAST(:before AS timestamptz) IS NULL OR occurred_at < :before)
                ORDER BY occurred_at DESC LIMIT :lim
                """)
                .param("store", StoreContext.require()).param("before", before == null ? null : java.sql.Timestamp.from(before))
                .param("lim", lim)
                .query().listOfRows();
    }
}
