package com.freshmart.support;

import com.freshmart.store.StoreContext;
import com.freshmart.store.StoreService;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.Map;
import java.util.function.Supplier;

/** Test-side reads that go through the real tenant mechanism (transaction-scoped store context), as production code must. */
@Component
public class TestDb {
    private final JdbcTemplate jdbc;
    private final StoreService stores;
    private final TransactionTemplate tx;

    public TestDb(JdbcTemplate jdbc, StoreService stores, TransactionTemplate tx) { this.jdbc = jdbc; this.stores = stores; this.tx = tx; }

    public <T> T inStore(Supplier<T> work) { return StoreContext.callAs(stores.defaultStore().id(), () -> tx.execute(s -> work.get())); }
    public <T> T one(String sql, Class<T> type, Object... args) { return inStore(() -> jdbc.queryForObject(sql, type, args)); }
    public Map<String, Object> row(String sql, Object... args) { return inStore(() -> jdbc.queryForMap(sql, args)); }
    public int update(String sql, Object... args) { return inStore(() -> jdbc.update(sql, args)); }
}
