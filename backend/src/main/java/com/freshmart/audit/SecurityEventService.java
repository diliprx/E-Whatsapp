package com.freshmart.audit;

import com.freshmart.common.RequestIdFilter;
import com.freshmart.store.StoreContext;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import java.util.Map;
import java.util.UUID;

/** Security events are persisted in their OWN transaction so they survive a rollback of the failing request. */
@Service
public class SecurityEventService {
    private final JdbcClient jdbc;
    private final ObjectMapper mapper;

    public SecurityEventService(JdbcClient jdbc, ObjectMapper mapper) {
        this.jdbc = jdbc;
        this.mapper = mapper;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void record(String eventType, String severity, UUID actorUserId, String ip, Map<String, ?> details) {
        jdbc.sql("""
                INSERT INTO security_events(store_id, event_type, severity, actor_user_id, ip, details, request_id)
                VALUES (:store, :type, :sev, :actor, :ip, CAST(:details AS jsonb), :rid)
                """)
                .param("store", StoreContext.require()).param("type", eventType).param("sev", severity)
                .param("actor", actorUserId).param("ip", ip)
                .param("details", mapper.writeValueAsString(AuditService.redact(details)))
                .param("rid", RequestIdFilter.current())
                .update();
    }
}
