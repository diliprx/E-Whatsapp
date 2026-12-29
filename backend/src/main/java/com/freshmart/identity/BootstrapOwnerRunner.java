package com.freshmart.identity;

import com.freshmart.audit.AuditService;
import com.freshmart.common.AppProperties;
import com.freshmart.security.PasswordPolicy;
import com.freshmart.store.StoreContext;
import com.freshmart.store.StoreService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * One-time owner creation from environment variables, only when the store has no users at all.
 * The account must change its password and enrol MFA at first login. Unset the BOOTSTRAP_* variables afterwards.
 */
@Component
public class BootstrapOwnerRunner implements ApplicationRunner {
    private static final Logger log = LoggerFactory.getLogger(BootstrapOwnerRunner.class);
    private final AppProperties props;
    private final StoreService stores;
    private final UserRepository users;
    private final RoleDirectory roles;
    private final PasswordEncoder encoder;
    private final PasswordPolicy policy;
    private final AuditService audit;
    private final TransactionTemplate tx;
    private final SmsOtpService smsOtp;

    public BootstrapOwnerRunner(AppProperties props, StoreService stores, UserRepository users, RoleDirectory roles,
                                PasswordEncoder encoder, PasswordPolicy policy, AuditService audit, TransactionTemplate tx, SmsOtpService smsOtp) {
        this.smsOtp = smsOtp;
        this.props = props; this.stores = stores; this.users = users; this.roles = roles;
        this.encoder = encoder; this.policy = policy; this.audit = audit; this.tx = tx;
    }

    @Override
    public void run(ApplicationArguments args) {
        String email = AuthService.normalizeEmail(props.bootstrap().ownerEmail());
        if (email.isEmpty()) return;
        UUID storeId = stores.defaultStore().id();
        StoreContext.runAs(storeId, () -> tx.executeWithoutResult(status -> {
            if (users.countByStoreId(storeId) > 0) {
                log.info("Bootstrap owner skipped: store already has users. Remove BOOTSTRAP_* settings.");
                return;
            }
            policy.validate(props.bootstrap().ownerPassword(), email);   // fails startup without echoing the password
            String phone = props.bootstrap().ownerPhone();
            if (smsOtp.enabled() && (phone == null || phone.isBlank())) throw new IllegalStateException("BOOTSTRAP_OWNER_PHONE is required while SMS codes are enabled");
            UserAccount owner = new UserAccount(storeId, email, "Owner", encoder.encode(props.bootstrap().ownerPassword()), true);
            if (phone != null && !phone.isBlank()) owner.setPhoneEnc(smsOtp.encryptPhone(owner.getId(), phone));
            UserAccount u = users.saveAndFlush(owner);
            roles.replaceRoles(storeId, u.getId(), List.of(roles.roleIds().get("OWNER")), null);
            audit.record(null, "bootstrap", "OWNER_BOOTSTRAPPED", "user", u.getId().toString(), Map.of("email", email));
            log.warn("Bootstrap OWNER created. Remove BOOTSTRAP_OWNER_* from the environment now.");
        }));
    }
}
