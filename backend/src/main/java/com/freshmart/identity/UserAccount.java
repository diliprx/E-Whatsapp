package com.freshmart.identity;

import jakarta.persistence.*;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "users")
public class UserAccount {
    @Id private UUID id;
    @Column(name = "store_id", nullable = false, updatable = false) private UUID storeId;
    @Column(nullable = false) private String email;
    @Column(name = "display_name", nullable = false) private String displayName;
    @Column(name = "password_hash", nullable = false) private String passwordHash;
    @Column(nullable = false) private String status = "ACTIVE";
    @Column(name = "must_change_password", nullable = false) private boolean mustChangePassword;
    @Column(name = "password_changed_at") private Instant passwordChangedAt;
    @Column(name = "last_login_at") private Instant lastLoginAt;
    @Column(name = "phone_enc") private String phoneEnc;
    @Version private long version;

    protected UserAccount() {}

    public UserAccount(UUID storeId, String email, String displayName, String passwordHash, boolean mustChange) {
        this.id = UUID.randomUUID();
        this.storeId = storeId;
        this.email = email;
        this.displayName = displayName;
        this.passwordHash = passwordHash;
        this.mustChangePassword = mustChange;
    }

    public UUID getId() { return id; }
    public UUID getStoreId() { return storeId; }
    public String getEmail() { return email; }
    public String getDisplayName() { return displayName; }
    public String getPasswordHash() { return passwordHash; }
    public boolean isActive() { return "ACTIVE".equals(status); }
    public String getStatus() { return status; }
    public boolean isMustChangePassword() { return mustChangePassword; }
    public Instant getLastLoginAt() { return lastLoginAt; }

    public void setStatus(String s) { this.status = s; }
    public void setPassword(String hash, boolean mustChange, Instant now) {
        this.passwordHash = hash; this.mustChangePassword = mustChange; this.passwordChangedAt = now;
    }
    public String getPhoneEnc() { return phoneEnc; }
    public void setPhoneEnc(String phoneEnc) { this.phoneEnc = phoneEnc; }
    public void markLogin(Instant now) { this.lastLoginAt = now; }
}
