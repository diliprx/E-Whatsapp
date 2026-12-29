package com.freshmart.config;

import com.freshmart.store.StoreAwareTransactionManager;
import jakarta.persistence.EntityManagerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.transaction.PlatformTransactionManager;

import java.time.Clock;

@Configuration
@org.springframework.scheduling.annotation.EnableScheduling
public class PersistenceConfig {

    /** Replaces Boot's default JpaTransactionManager so every transaction is bound to the current store (RLS). */
    @Bean
    PlatformTransactionManager transactionManager(EntityManagerFactory emf) {
        return new StoreAwareTransactionManager(emf);
    }

    @Bean
    Clock clock() {
        return Clock.systemUTC();
    }
}
