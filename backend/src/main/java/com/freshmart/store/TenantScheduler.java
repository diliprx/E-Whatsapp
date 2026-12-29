package com.freshmart.store;

import org.springframework.stereotype.Component;

import java.util.UUID;
import java.util.function.Consumer;

/** Runs background work once per active store with that store bound as the tenant context (schedulers have no user session). */
@Component
public class TenantScheduler {
    private final StoreService stores;

    public TenantScheduler(StoreService stores) { this.stores = stores; }

    public void forEachActiveStore(Consumer<UUID> work) {
        for (UUID id : stores.activeStoreIds()) StoreContext.runAs(id, () -> work.accept(id));
    }
}
