package com.freshmart.store;

import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Callable;

/**
 * Per-thread "current store". It is copied into PostgreSQL as a TRANSACTION-LOCAL setting
 * ({@code set_config('app.store_id', ?, true)}) by {@link StoreAwareTransactionManager} when every
 * transaction begins, and Row-Level Security policies read it. If nothing is set, no row is visible.
 * Never derive this from request parameters: it comes from the authenticated session or from system code.
 */
public final class StoreContext {
    private static final ThreadLocal<UUID> CURRENT = new ThreadLocal<>();
    private StoreContext() {}

    public static Optional<UUID> current() { return Optional.ofNullable(CURRENT.get()); }

    public static UUID require() {
        return current().orElseThrow(() -> new IllegalStateException("No store context bound to this thread"));
    }

    public static void set(UUID storeId) { CURRENT.set(storeId); }
    public static void clear() { CURRENT.remove(); }

    /** Runs code (e.g. schedulers, bootstrap) as a specific store, restoring the previous context afterwards. */
    public static <T> T callAs(UUID storeId, Callable<T> action) {
        UUID previous = CURRENT.get();
        CURRENT.set(storeId);
        try {
            return action.call();
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException(e);
        } finally {
            if (previous == null) CURRENT.remove(); else CURRENT.set(previous);
        }
    }

    public static void runAs(UUID storeId, Runnable action) {
        callAs(storeId, () -> { action.run(); return null; });
    }
}
