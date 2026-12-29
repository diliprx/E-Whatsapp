package com.freshmart.audit;

import com.freshmart.support.IntegrationTest;
import com.freshmart.support.TestInfra;
import com.freshmart.store.StoreContext;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.*;
import java.util.concurrent.*;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AuditChainIT extends IntegrationTest {
    @Autowired AuditService audit;
    @Autowired TransactionTemplate tx;
    @Autowired JdbcTemplate jdbc;

    private UUID newStore() throws Exception {
        UUID id = UUID.randomUUID();
        try (Connection c = TestInfra.adminConnection(); PreparedStatement p = c.prepareStatement("INSERT INTO stores(id, slug, display_name) VALUES (?,?, 'T')")) {
            p.setObject(1, id); p.setString(2, "audit-" + id.toString().substring(0, 8)); p.execute();
        }
        return id;
    }

    private void write(UUID store, String action, Map<String, ?> details) {
        StoreContext.runAs(store, () -> tx.executeWithoutResult(s -> audit.record(null, "test", action, "thing", "1", details)));
    }

    private Long verify(UUID store) {
        return StoreContext.callAs(store, () -> tx.execute(s -> jdbc.queryForObject("SELECT verify_audit_chain(?)", Long.class, store)));
    }

    @Test void chainIsContiguousAndVerifies() throws Exception {
        UUID s = newStore();
        for (int i = 0; i < 3; i++) write(s, "ACTION_" + i, Map.of("i", i));
        assertThat(verify(s)).isNull();
        List<Long> seqs = StoreContext.callAs(s, () -> tx.execute(x -> jdbc.queryForList("SELECT seq FROM audit_logs ORDER BY seq", Long.class)));
        assertThat(seqs).containsExactly(1L, 2L, 3L);
    }

    @Test void appRoleCannotUpdateDeleteOrTruncate() throws Exception {
        UUID s = newStore();
        write(s, "ONE", Map.of());
        for (String sql : List.of("UPDATE audit_logs SET action='HACKED'", "DELETE FROM audit_logs", "TRUNCATE audit_logs",
                "UPDATE security_events SET severity='INFO'", "DELETE FROM security_events")) {
            assertThatThrownBy(() -> StoreContext.runAs(s, () -> tx.executeWithoutResult(x -> jdbc.execute(sql)))).as(sql)
                    .isInstanceOf(DataAccessException.class);
        }
    }

    @Test void tamperingByAPrivilegedUserIsDetected() throws Exception {
        UUID s = newStore();
        for (int i = 0; i < 4; i++) write(s, "ACTION_" + i, Map.of("i", i));
        try (Connection c = TestInfra.adminConnection(); Statement st = c.createStatement()) {
            st.execute("ALTER TABLE audit_logs DISABLE TRIGGER audit_no_mutation");
            st.execute("UPDATE audit_logs SET details = '{\"i\": 999}'::jsonb WHERE store_id = '" + s + "' AND seq = 2");
            st.execute("ALTER TABLE audit_logs ENABLE TRIGGER audit_no_mutation");
        }
        assertThat(verify(s)).isEqualTo(2L);
    }

    @Test void concurrentWritersProduceOneUnbrokenChain() throws Exception {
        UUID s = newStore();
        ExecutorService pool = Executors.newFixedThreadPool(8);
        List<Future<?>> fs = new ArrayList<>();
        for (int t = 0; t < 8; t++) fs.add(pool.submit(() -> { for (int i = 0; i < 10; i++) write(s, "CONCURRENT", Map.of()); }));
        for (Future<?> f : fs) f.get(60, TimeUnit.SECONDS);
        pool.shutdownNow();
        assertThat(verify(s)).isNull();
        Long max = StoreContext.callAs(s, () -> tx.execute(x -> jdbc.queryForObject("SELECT max(seq) FROM audit_logs", Long.class)));
        assertThat(max).isEqualTo(80L);
    }

    @Test void secretsAreRedactedFromDetails() throws Exception {
        UUID s = newStore();
        write(s, "LOGIN", Map.of("password", "hunter2-hunter2", "otpCode", "123456", "ok", "yes"));
        String details = StoreContext.callAs(s, () -> tx.execute(x -> jdbc.queryForObject("SELECT details::text FROM audit_logs", String.class)));
        assertThat(details).doesNotContain("hunter2").doesNotContain("123456").contains("[REDACTED]").contains("yes");
    }

    @Test void applicationCannotForgeHashOrSequence() throws Exception {
        UUID s = newStore();
        write(s, "ACT", Map.of());
        StoreContext.runAs(s, () -> tx.executeWithoutResult(x -> jdbc.update(
                "INSERT INTO audit_logs(store_id, seq, action, details, row_hash, prev_hash) VALUES (?, 77, 'FORGED', '{}', '\\x01'::bytea, '\\x02'::bytea)", s)));
        assertThat(verify(s)).isNull();                                   // trigger overwrote seq/hashes: chain still valid
        List<Long> seqs = StoreContext.callAs(s, () -> tx.execute(x -> jdbc.queryForList("SELECT seq FROM audit_logs ORDER BY seq", Long.class)));
        assertThat(seqs).containsExactly(1L, 2L);
    }
}
