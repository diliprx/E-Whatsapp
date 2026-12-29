package com.freshmart.identity;

import com.freshmart.audit.AuditService;
import com.freshmart.audit.SecurityEventService;
import com.freshmart.common.ApiException;
import com.freshmart.security.PasswordPolicy;
import org.springframework.data.domain.PageRequest;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.util.*;

/** Staff management. All lookups are scoped by the caller's store; ids from other stores resolve to 404 (no IDOR). */
@Service
public class UserAdminService {
    public record UserView(UUID id, String email, String displayName, String status, List<String> roles, String phoneHint) {}

    private final UserRepository users;
    private final RoleDirectory roles;
    private final MfaRepository mfa;
    private final SessionService sessions;
    private final PasswordEncoder encoder;
    private final PasswordPolicy policy;
    private final AuditService audit;
    private final SecurityEventService events;
    private final Clock clock;

    private final SmsOtpService smsOtp;

    public UserAdminService(UserRepository users, RoleDirectory roles, MfaRepository mfa, SessionService sessions,
                            PasswordEncoder encoder, PasswordPolicy policy, AuditService audit, SecurityEventService events, Clock clock, SmsOtpService smsOtp) {
        this.smsOtp = smsOtp;
        this.users = users; this.roles = roles; this.mfa = mfa; this.sessions = sessions; this.encoder = encoder;
        this.policy = policy; this.audit = audit; this.events = events; this.clock = clock;
    }

    @Transactional(readOnly = true)
    public List<UserView> list(AdminPrincipal actor, int page, int size) {
        int sz = Math.max(1, Math.min(size, 100));
        return users.findByStoreIdOrderByEmail(actor.storeId(), PageRequest.of(Math.max(0, page), sz)).stream()
                .map(u -> view(u)).toList();
    }

    @Transactional
    public UserView create(AdminPrincipal actor, String rawEmail, String displayName, String tempPassword, List<String> roleCodes) { return create(actor, rawEmail, displayName, tempPassword, roleCodes, null); }

    @Transactional
    public UserView create(AdminPrincipal actor, String rawEmail, String displayName, String tempPassword, List<String> roleCodes, String phone) {
        String email = AuthService.normalizeEmail(rawEmail);
        if (!email.matches("^[^@\\s]{1,64}@[^@\\s]{1,189}$")) throw ApiException.badRequest("INVALID_EMAIL", "Invalid email");
        policy.validate(tempPassword, email);
        if (users.findByStoreIdAndEmail(actor.storeId(), email).isPresent()) throw ApiException.conflict("EMAIL_EXISTS", "Email already in use");
        List<UUID> roleIds = resolveRoles(roleCodes);
        if (smsOtp.enabled() && (phone == null || phone.isBlank())) throw ApiException.badRequest("PHONE_REQUIRED", "A mobile number is required: staff sign in with an SMS code");
        UserAccount u = new UserAccount(actor.storeId(), email, displayName.trim(), encoder.encode(tempPassword), true);
        if (phone != null && !phone.isBlank()) u.setPhoneEnc(smsOtp.encryptPhone(u.getId(), phone));
        u = users.saveAndFlush(u);
        roles.replaceRoles(actor.storeId(), u.getId(), roleIds, actor.userId());
        audit.record(actor.userId(), actor.email(), "USER_CREATED", "user", u.getId().toString(),
                Map.of("email", email, "roles", roleCodes));
        return view(u);
    }

    @Transactional
    public UserView setRoles(AdminPrincipal actor, UUID id, List<String> roleCodes) {
        UserAccount u = target(actor, id);
        if (u.getId().equals(actor.userId())) throw ApiException.forbidden("SELF_CHANGE", "You cannot change your own roles");
        List<String> before = roles.roleCodesOf(actor.storeId(), id);
        List<UUID> ids = resolveRoles(roleCodes);
        roles.replaceRoles(actor.storeId(), id, ids, actor.userId());
        ensureOwnerRemains(actor);
        sessions.revokeAllForUser(actor.storeId(), id, "ROLES_CHANGED", null);
        audit.record(actor.userId(), actor.email(), "USER_ROLES_CHANGED", "user", id.toString(), Map.of("before", before, "after", roleCodes));
        events.record("ROLES_CHANGED", "INFO", actor.userId(), null, Map.of("target", id.toString()));
        return view(u);
    }

    @Transactional
    public UserView setStatus(AdminPrincipal actor, UUID id, boolean enabled) {
        UserAccount u = target(actor, id);
        if (u.getId().equals(actor.userId())) throw ApiException.forbidden("SELF_CHANGE", "You cannot change your own status");
        u.setStatus(enabled ? "ACTIVE" : "DISABLED");
        users.saveAndFlush(u);
        ensureOwnerRemains(actor);
        if (!enabled) sessions.revokeAllForUser(actor.storeId(), id, "ACCOUNT_DISABLED", null);
        audit.record(actor.userId(), actor.email(), enabled ? "USER_ENABLED" : "USER_DISABLED", "user", id.toString(), Map.of());
        return view(u);
    }

    /** Changing where sign-in codes go is account takeover if abused, so: USER_MANAGE + fresh code (controller), all of the target's sessions end, high-severity event. The number is never written to logs. */
    @Transactional
    public UserView setPhone(AdminPrincipal actor, UUID id, String phone) {
        UserAccount u = target(actor, id);
        u.setPhoneEnc(smsOtp.encryptPhone(u.getId(), phone));
        users.saveAndFlush(u);
        sessions.revokeAllForUser(actor.storeId(), id, "PHONE_CHANGED", null);
        audit.record(actor.userId(), actor.email(), "USER_PHONE_CHANGED", "user", id.toString(), Map.of());
        events.record("USER_PHONE_CHANGED", "HIGH", actor.userId(), null, Map.of("target", id.toString()));
        return view(u);
    }

    /** Recovery path for a lost authenticator: wipes MFA, forces re-enrolment at next login, kills sessions. */
    @Transactional
    public void resetMfa(AdminPrincipal actor, UUID id) {
        UserAccount u = target(actor, id);
        mfa.deleteAll(actor.storeId(), id);
        sessions.revokeAllForUser(actor.storeId(), id, "MFA_RESET", null);
        audit.record(actor.userId(), actor.email(), "USER_MFA_RESET", "user", u.getId().toString(), Map.of());
        events.record("MFA_RESET", "HIGH", actor.userId(), null, Map.of("target", id.toString()));
    }

    @Transactional
    public void resetPassword(AdminPrincipal actor, UUID id, String tempPassword) {
        UserAccount u = target(actor, id);
        policy.validate(tempPassword, u.getEmail());
        u.setPassword(encoder.encode(tempPassword), true, clock.instant());
        users.save(u);
        sessions.revokeAllForUser(actor.storeId(), id, "PASSWORD_RESET", null);
        audit.record(actor.userId(), actor.email(), "USER_PASSWORD_RESET", "user", id.toString(), Map.of());
    }

    private UserAccount target(AdminPrincipal actor, UUID id) {
        return users.findByStoreIdAndId(actor.storeId(), id).orElseThrow(() -> ApiException.notFound("User"));
    }

    private void ensureOwnerRemains(AdminPrincipal actor) {
        if (roles.activeOwnerCount(actor.storeId()) < 1)
            throw ApiException.conflict("LAST_OWNER", "The store must keep at least one active OWNER");
    }

    private List<UUID> resolveRoles(List<String> codes) {
        if (codes == null || codes.isEmpty()) throw ApiException.badRequest("ROLES_REQUIRED", "At least one role is required");
        Map<String, UUID> all = roles.roleIds();
        List<UUID> ids = new ArrayList<>();
        for (String c : new LinkedHashSet<>(codes)) {
            UUID id = all.get(c);
            if (id == null) throw ApiException.badRequest("UNKNOWN_ROLE", "Unknown role");
            ids.add(id);
        }
        return ids;
    }

    private UserView view(UserAccount u) {
        return new UserView(u.getId(), u.getEmail(), u.getDisplayName(), u.getStatus(), roles.roleCodesOf(u.getStoreId(), u.getId()), smsOtp.hintOf(u));
    }
}
