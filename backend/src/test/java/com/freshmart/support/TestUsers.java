package com.freshmart.support;

import com.freshmart.identity.*;
import com.freshmart.security.FieldCipher;
import com.freshmart.security.TotpService;
import com.freshmart.store.StoreContext;
import com.freshmart.store.StoreService;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;
import java.util.UUID;

/** Creates staff accounts directly (bypassing the API) so tests control roles/MFA state. Test-only bean. */
@Component
public class TestUsers {
    public static final String PASSWORD = "Pw-" + UUID.randomUUID() + "-aB9";   // random per run
    public record Account(UUID id, String email, String password, String mfaSecret) {}

    private final UserRepository users;
    private final RoleDirectory roles;
    private final MfaRepository mfa;
    private final PasswordEncoder encoder;
    private final FieldCipher cipher;
    private final TotpService totp;
    private final StoreService stores;
    private final TransactionTemplate tx;
    private final SmsOtpService smsOtp;

    public TestUsers(UserRepository users, RoleDirectory roles, MfaRepository mfa, PasswordEncoder encoder, FieldCipher cipher,
                     TotpService totp, StoreService stores, TransactionTemplate tx, SmsOtpService smsOtp) {
        this.smsOtp = smsOtp;
        this.users = users; this.roles = roles; this.mfa = mfa; this.encoder = encoder; this.cipher = cipher;
        this.totp = totp; this.stores = stores; this.tx = tx;
    }

    /** Registers a sign-in phone for an account (as the owner would). */
    public void setPhone(UUID userId, String rawPhone) {
        UUID storeId = stores.defaultStore().id();
        StoreContext.runAs(storeId, () -> tx.executeWithoutResult(s -> {
            UserAccount u = users.findByStoreIdAndId(storeId, userId).orElseThrow();
            u.setPhoneEnc(smsOtp.encryptPhone(userId, rawPhone));
            users.saveAndFlush(u);
        }));
    }

    public Account create(String role, boolean withMfa) { return create(List.of(role), withMfa, false); }

    public Account create(List<String> roleCodes, boolean withMfa, boolean mustChangePassword) {
        UUID storeId = stores.defaultStore().id();
        return StoreContext.callAs(storeId, () -> tx.execute(s -> {
            String email = roleCodes.get(0).toLowerCase() + "-" + UUID.randomUUID().toString().substring(0, 8) + "@test.example";
            UserAccount u = users.saveAndFlush(new UserAccount(storeId, email, "Test " + roleCodes.get(0), encoder.encode(PASSWORD), mustChangePassword));
            var ids = roles.roleIds();
            roles.replaceRoles(storeId, u.getId(), roleCodes.stream().map(ids::get).toList(), null);
            String secret = null;
            if (withMfa) {
                secret = totp.newSecret();
                mfa.upsertUnconfirmed(storeId, u.getId(), cipher.encrypt(secret, "user_mfa:" + u.getId()));
                mfa.consumeStep(storeId, u.getId(), 1, true);
            }
            return new Account(u.getId(), email, PASSWORD, secret);
        }));
    }
}
