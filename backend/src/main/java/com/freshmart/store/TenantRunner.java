package com.freshmart.store;

import org.springframework.stereotype.Component;

import java.util.UUID;
import java.util.concurrent.Callable;

/**
 * Runs code for a tenant that an UNAUTHENTICATED channel (the WhatsApp webhook) has resolved from a verified, server-side mapping.
 * ArchUnit restricts who may use it; the tenant must never come from request content.
 */
@Component
public class TenantRunner {
    private final StoreService stores;

    public TenantRunner(StoreService stores) { this.stores = stores; }

    /** Single-shop deployment: the configured default store. Multi-shop will resolve by a verified channel-to-store route table. */
    public <T> T callInDefaultStore(Callable<T> work) {
        return StoreContext.callAs(stores.defaultStore().id(), work);
    }

    public void runInStore(UUID store, Runnable work) { StoreContext.runAs(store, work); }
}
