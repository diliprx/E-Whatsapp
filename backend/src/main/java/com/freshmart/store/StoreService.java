package com.freshmart.store;

import com.freshmart.common.AppProperties;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

/** Resolves the tenant BEFORE a store context exists (login). The `stores` table is intentionally not RLS-protected. */
@Service
public class StoreService {
    private final JdbcClient jdbc;
    private final AppProperties props;
    private final AtomicReference<Store> defaultStore = new AtomicReference<>();

    public StoreService(JdbcClient jdbc, AppProperties props) {
        this.jdbc = jdbc;
        this.props = props;
    }

    /** Single-shop launch: the configured slug. Multi-shop later: resolve from host/slug of the request. */
    public Store defaultStore() {
        Store s = defaultStore.get();
        if (s == null) {
            s = findBySlug(props.store().slug())
                    .orElseThrow(() -> new IllegalStateException("Configured store slug not found: " + props.store().slug()));
            defaultStore.set(s);
        }
        return s;
    }

    public java.util.List<UUID> activeStoreIds() {
        return jdbc.sql("SELECT id FROM stores WHERE active ORDER BY created_at").query((rs, n) -> (UUID) rs.getObject(1)).list();
    }

    public Optional<Store> findBySlug(String slug) {
        return jdbc.sql("SELECT id, slug, display_name, active FROM stores WHERE slug = :slug")
                .param("slug", slug)
                .query((rs, n) -> new Store((UUID) rs.getObject("id"), rs.getString("slug"),
                        rs.getString("display_name"), rs.getBoolean("active")))
                .optional();
    }
}
