package com.freshmart.store;

import jakarta.persistence.EntityManagerFactory;
import org.springframework.orm.jpa.EntityManagerHolder;
import org.springframework.orm.jpa.JpaTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.UUID;
import org.springframework.jdbc.datasource.DataSourceUtils;
import org.springframework.transaction.CannotCreateTransactionException;

/**
 * Binds the current {@link StoreContext} into the database session for the lifetime of each new transaction.
 * Using {@code set_config(..., is_local => true)} the value disappears automatically at COMMIT/ROLLBACK, so a pooled
 * connection can never leak one store's context into the next request. With no context the setting stays unset
 * and Row-Level Security hides everything (fail-closed).
 */
public class StoreAwareTransactionManager extends JpaTransactionManager {

    public StoreAwareTransactionManager(EntityManagerFactory emf) {
        super(emf);
    }

    @Override
    protected void doBegin(Object transaction, TransactionDefinition definition) {
        super.doBegin(transaction, definition);
        UUID storeId = StoreContext.current().orElse(null);
        if (storeId == null) return;
        EntityManagerHolder holder = (EntityManagerHolder)
                TransactionSynchronizationManager.getResource(obtainEntityManagerFactory());
        if (holder == null) throw new CannotCreateTransactionException("No EntityManager bound after transaction begin");
        try {
            var handle = getJpaDialect().getJdbcConnection(holder.getEntityManager(), definition.isReadOnly());
            Connection c = handle.getConnection();
            try (PreparedStatement ps = c.prepareStatement("SELECT set_config('app.store_id', ?, true)")) {
                ps.setString(1, storeId.toString());
                ps.execute();
            } finally {
                getJpaDialect().releaseJdbcConnection(handle, holder.getEntityManager());
            }
        } catch (SQLException e) {
            // Roll back the half-started transaction rather than run without tenant context.
            doCleanupAfterCompletion(transaction);
            throw new CannotCreateTransactionException("Could not bind store context", e);
        }
    }
}
