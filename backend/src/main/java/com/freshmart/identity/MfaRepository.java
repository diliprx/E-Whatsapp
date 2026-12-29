package com.freshmart.identity;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.util.Optional;
import java.util.UUID;

/** MFA secrets and recovery codes (SQL kept explicit: conditional UPDATEs give race-free replay protection). */
@Repository
public class MfaRepository {
    public record MfaRow(String secretEnc, boolean confirmed, long lastUsedStep) {}

    private final JdbcClient jdbc;

    public MfaRepository(JdbcClient jdbc) { this.jdbc = jdbc; }

    public Optional<MfaRow> find(UUID storeId, UUID userId) {
        return jdbc.sql("SELECT secret_enc, confirmed_at IS NOT NULL AS confirmed, last_used_step FROM user_mfa WHERE store_id=:s AND user_id=:u")
                .param("s", storeId).param("u", userId)
                .query((rs, n) -> new MfaRow(rs.getString(1), rs.getBoolean(2), rs.getLong(3))).optional();
    }

    public void upsertUnconfirmed(UUID storeId, UUID userId, String secretEnc) {
        jdbc.sql("""
                INSERT INTO user_mfa(user_id, store_id, secret_enc) VALUES (:u,:s,:e)
                ON CONFLICT (user_id) DO UPDATE SET secret_enc = EXCLUDED.secret_enc, last_used_step = 0
                WHERE user_mfa.confirmed_at IS NULL
                """).param("s", storeId).param("u", userId).param("e", secretEnc).update();
    }

    /** @return true only if this call advanced the step (so a code can be used exactly once). */
    public boolean consumeStep(UUID storeId, UUID userId, long step, boolean confirm) {
        return jdbc.sql("UPDATE user_mfa SET last_used_step = :step, confirmed_at = CASE WHEN :confirm THEN coalesce(confirmed_at, now()) ELSE confirmed_at END " +
                        "WHERE store_id=:s AND user_id=:u AND last_used_step < :step")
                .param("step", step).param("confirm", confirm).param("s", storeId).param("u", userId).update() == 1;
    }

    public void replaceRecoveryCodes(UUID storeId, UUID userId, java.util.List<byte[]> hashes) {
        jdbc.sql("DELETE FROM user_recovery_codes WHERE store_id=:s AND user_id=:u").param("s", storeId).param("u", userId).update();
        for (byte[] h : hashes) {
            jdbc.sql("INSERT INTO user_recovery_codes(id, store_id, user_id, code_hash) VALUES (:id,:s,:u,:h)")
                    .param("id", UUID.randomUUID()).param("s", storeId).param("u", userId).param("h", h).update();
        }
    }

    public boolean consumeRecoveryCode(UUID storeId, UUID userId, byte[] hash) {
        return jdbc.sql("UPDATE user_recovery_codes SET used_at = now() WHERE store_id=:s AND user_id=:u AND code_hash=:h AND used_at IS NULL")
                .param("s", storeId).param("u", userId).param("h", hash).update() == 1;
    }

    public void deleteAll(UUID storeId, UUID userId) {
        jdbc.sql("DELETE FROM user_recovery_codes WHERE store_id=:s AND user_id=:u").param("s", storeId).param("u", userId).update();
        jdbc.sql("DELETE FROM user_mfa WHERE store_id=:s AND user_id=:u").param("s", storeId).param("u", userId).update();
    }
}
