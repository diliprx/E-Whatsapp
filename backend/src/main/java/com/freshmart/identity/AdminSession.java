package com.freshmart.identity;

import jakarta.persistence.*;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "admin_sessions")
public class AdminSession {
    @Id private UUID id;
    @Column(name = "store_id", nullable = false, updatable = false) private UUID storeId;
    @Column(name = "user_id", nullable = false, updatable = false) private UUID userId;
    @Column(name = "token_hash", nullable = false, updatable = false) private byte[] tokenHash;
    @Enumerated(EnumType.STRING) @Column(nullable = false) private SessionState state;
    @Column(name = "last_seen_at", nullable = false) private Instant lastSeenAt;
    @Column(name = "expires_at", nullable = false, updatable = false) private Instant expiresAt;
    @Column(name = "mfa_verified_at") private Instant mfaVerifiedAt;
    @Column(name = "mfa_failures", nullable = false) private int mfaFailures;
    @Column(name = "revoked_at") private Instant revokedAt;
    @Column(name = "revoked_reason") private String revokedReason;
    private String ip;
    @Column(name = "user_agent") private String userAgent;

    protected AdminSession() {}

    public AdminSession(UUID storeId, UUID userId, byte[] tokenHash, SessionState state, Instant now, Instant expiresAt,
                        Instant mfaVerifiedAt, String ip, String userAgent) {
        this.id = UUID.randomUUID();
        this.storeId = storeId; this.userId = userId; this.tokenHash = tokenHash; this.state = state;
        this.lastSeenAt = now; this.expiresAt = expiresAt; this.mfaVerifiedAt = mfaVerifiedAt;
        this.ip = ip; this.userAgent = userAgent == null ? null : userAgent.substring(0, Math.min(userAgent.length(), 200));
    }

    public UUID getId() { return id; }
    public UUID getStoreId() { return storeId; }
    public UUID getUserId() { return userId; }
    public SessionState getState() { return state; }
    public Instant getLastSeenAt() { return lastSeenAt; }
    public Instant getExpiresAt() { return expiresAt; }
    public Instant getMfaVerifiedAt() { return mfaVerifiedAt; }
    public int getMfaFailures() { return mfaFailures; }
    public Instant getRevokedAt() { return revokedAt; }
    public String getIp() { return ip; }
    public String getUserAgent() { return userAgent; }

    public void touch(Instant now) { this.lastSeenAt = now; }
    public void markMfaVerified(Instant now) { this.mfaVerifiedAt = now; this.mfaFailures = 0; }
    public int incrementMfaFailures() { return ++mfaFailures; }
    public void revoke(String reason, Instant now) { if (revokedAt == null) { revokedAt = now; revokedReason = reason; } }
}
