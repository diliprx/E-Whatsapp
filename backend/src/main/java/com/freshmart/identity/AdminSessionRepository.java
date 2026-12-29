package com.freshmart.identity;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface AdminSessionRepository extends JpaRepository<AdminSession, UUID> {
    Optional<AdminSession> findByTokenHash(byte[] tokenHash);

    @Query("select s from AdminSession s where s.storeId = :store and s.userId = :user and s.revokedAt is null")
    List<AdminSession> findLive(@Param("store") UUID store, @Param("user") UUID user);

    @Modifying
    @Query("update AdminSession s set s.revokedAt = :now, s.revokedReason = :reason " +
            "where s.storeId = :store and s.userId = :user and s.revokedAt is null and s.id <> :except")
    int revokeAll(@Param("store") UUID store, @Param("user") UUID user, @Param("reason") String reason,
                  @Param("now") Instant now, @Param("except") UUID except);
}
