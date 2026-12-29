package com.freshmart.identity;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface UserRepository extends JpaRepository<UserAccount, UUID> {
    Optional<UserAccount> findByStoreIdAndEmail(UUID storeId, String email);
    Optional<UserAccount> findByStoreIdAndId(UUID storeId, UUID id);
    List<UserAccount> findByStoreIdOrderByEmail(UUID storeId, Pageable page);
    long countByStoreId(UUID storeId);
}
