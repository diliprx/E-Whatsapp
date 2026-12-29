package com.freshmart.store;

import com.freshmart.identity.UserRepository;
import com.freshmart.support.IntegrationTest;
import com.freshmart.support.TestInfra;
import com.freshmart.support.TestUsers;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.util.*;
import java.util.concurrent.*;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Proves tenant isolation at the DATABASE layer, through the production transaction manager and the real app role. */
class TenantIsolationIT extends IntegrationTest {
    @Autowired TransactionTemplate tx;
    @Autowired JdbcTemplate jdbc;
    @Autowired StoreService stores;
    @Autowired TestUsers testUsers;
    @Autowired UserRepository userRepo;

    static UUID storeB = UUID.randomUUID();
    static UUID userB = UUID.randomUUID();

    @BeforeAll
    static void arrangeSecondStore() throws Exception {
        TestInfra.ensureStarted();
        try (Connection c = TestInfra.adminConnection()) {           // superuser bypasses RLS: arrange only
            try (PreparedStatement p = c.prepareStatement("INSERT INTO stores(id, slug, display_name) VALUES (?, ?, 'Store B')")) {
                p.setObject(1, storeB); p.setString(2, "store-b-" + storeB.toString().substring(0, 6)); p.execute();
            }
            try (PreparedStatement p = c.prepareStatement("INSERT INTO users(id, store_id, email, display_name, password_hash) VALUES (?, ?, 'b@b.example', 'B', 'x')")) {
                p.setObject(1, userB); p.setObject(2, storeB); p.execute();
            }
        }
    }

    private <T> T asStore(UUID store, java.util.function.Supplier<T> work) {
        return StoreContext.callAs(store, () -> tx.execute(s -> work.get()));
    }

    @Test void storeSeesOnlyItsOwnRows() {
        UUID a = stores.defaultStore().id();
        testUsers.create("MANAGER", true);
        List<UUID> seen = asStore(a, () -> jdbc.queryForList("SELECT store_id FROM users", UUID.class));
        assertThat(seen).isNotEmpty().containsOnly(a);
        List<UUID> seenB = asStore(storeB, () -> jdbc.queryForList("SELECT store_id FROM users", UUID.class));
        assertThat(seenB).containsOnly(storeB);
    }

    @Test void noContextMeansNoRows() {
        testUsers.create("MANAGER", true);
        Integer n = tx.execute(s -> jdbc.queryForObject("SELECT count(*) FROM users", Integer.class));
        assertThat(n).isZero();
        List<Map<String, Object>> audit = tx.execute(s -> jdbc.queryForList("SELECT 1 FROM audit_logs"));
        assertThat(audit).isEmpty();
    }

    @Test void cannotReadOrModifyAnotherStoresRowEvenWithItsId() {
        UUID a = stores.defaultStore().id();
        assertThat(asStore(a, () -> jdbc.queryForList("SELECT 1 FROM users WHERE id = ?", userB))).isEmpty();
        Integer updated = asStore(a, () -> jdbc.update("UPDATE users SET display_name='pwned' WHERE id = ?", userB));
        assertThat(updated).isZero();
        assertThat(asStore(a, () -> userRepo.findByStoreIdAndId(storeB, userB))).isEmpty();   // repository-level too
        assertThat(asStore(a, () -> userRepo.findById(userB))).isEmpty();
    }

    @Test void cannotInsertRowsForAnotherStore() {
        UUID a = stores.defaultStore().id();
        assertThatThrownBy(() -> asStore(a, () -> jdbc.update(
                "INSERT INTO users(id, store_id, email, display_name, password_hash) VALUES (?, ?, 'evil@x.example', 'E', 'x')",
                UUID.randomUUID(), storeB))).isInstanceOf(DataAccessException.class);
    }

    @Test void contextIsTransactionLocalAndNeverLeaksAcrossPooledConnections() {
        UUID a = stores.defaultStore().id();
        for (int i = 0; i < 30; i++) {
            assertThat(asStore(i % 2 == 0 ? a : storeB, () -> jdbc.queryForObject("SELECT app_store_id()", UUID.class)))
                    .isEqualTo(i % 2 == 0 ? a : storeB);
            String leaked = tx.execute(s -> jdbc.queryForObject("SELECT coalesce(current_setting('app.store_id', true), '')", String.class));
            assertThat(leaked).isEmpty();                       // next transaction on the pool starts clean
        }
    }

    @Test void concurrentRequestsKeepTheirOwnContext() throws Exception {
        UUID a = stores.defaultStore().id();
        ExecutorService pool = Executors.newFixedThreadPool(8);
        List<Future<Boolean>> results = new ArrayList<>();
        for (int t = 0; t < 8; t++) {
            UUID mine = t % 2 == 0 ? a : storeB;
            results.add(pool.submit(() -> {
                for (int i = 0; i < 100; i++) {
                    UUID got = asStore(mine, () -> jdbc.queryForObject("SELECT app_store_id()", UUID.class));
                    if (!mine.equals(got)) return false;
                }
                return true;
            }));
        }
        for (Future<Boolean> f : results) assertThat(f.get(60, TimeUnit.SECONDS)).isTrue();
        pool.shutdownNow();
    }

    @Test void appRoleCannotDisableRlsOrAlterSchema() {
        UUID a = stores.defaultStore().id();
        assertThatThrownBy(() -> asStore(a, () -> jdbc.queryForList("SET LOCAL row_security = off; SELECT * FROM users")))
                .isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> asStore(a, () -> { jdbc.execute("CREATE TABLE evil(id int)"); return null; })).isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> asStore(a, () -> { jdbc.execute("ALTER TABLE users DISABLE ROW LEVEL SECURITY"); return null; })).isInstanceOf(DataAccessException.class);
    }
}
