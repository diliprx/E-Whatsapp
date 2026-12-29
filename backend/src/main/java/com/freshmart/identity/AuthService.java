package com.freshmart.identity;

import com.freshmart.audit.AuditService;
import com.freshmart.audit.SecurityEventService;
import com.freshmart.common.ApiException;
import com.freshmart.common.Hashing;
import com.freshmart.common.AppProperties;
import com.freshmart.security.FieldCipher;
import com.freshmart.security.PasswordPolicy;
import com.freshmart.security.TotpService;
import com.freshmart.store.StoreService;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.*;

/**
 * Authentication state machine:  password -> [password change] -> [MFA enrol | MFA verify] -> ACTIVE.
 * Roles flagged mfa_required (OWNER, FINANCE_STAFF) can never reach ACTIVE without a verified second factor.
 * Failures are answered uniformly (no account enumeration) and always cost one password-hash computation.
 */
@Service
public class AuthService {
    private static final String RECOVERY_ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";
    private static final int MAX_MFA_FAILURES_PER_SESSION = 5;
    private static final ApiException BAD_CREDS = ApiException.unauthorized("INVALID_CREDENTIALS", "Invalid credentials");

    public record LoginResult(SessionService.Issued session, SessionState state) {}
    public record EnrolStart(String secret, String otpAuthUri) {}
    public record EnrolDone(SessionService.Issued session, List<String> recoveryCodes) {}

    private final UserRepository users;
    private final RoleDirectory roles;
    private final MfaRepository mfa;
    private final SessionService sessions;
    private final AdminSessionRepository sessionRepo;
    private final LoginAttemptService attempts;
    private final PasswordEncoder encoder;
    private final PasswordPolicy policy;
    private final FieldCipher cipher;
    private final TotpService totp;
    private final AuditService audit;
    private final SecurityEventService events;
    private final StoreService stores;
    private final AppProperties props;
    private final Clock clock;
    private final SmsOtpService smsOtp;
    private final SecureRandom random = new SecureRandom();
    private final String dummyHash;

    public AuthService(UserRepository users, RoleDirectory roles, MfaRepository mfa, SessionService sessions, AdminSessionRepository sessionRepo,
                       LoginAttemptService attempts, PasswordEncoder encoder, PasswordPolicy policy, FieldCipher cipher,
                       TotpService totp, AuditService audit, SecurityEventService events, StoreService stores,
                       AppProperties props, Clock clock, SmsOtpService smsOtp) {
        this.smsOtp = smsOtp;
        this.users = users; this.roles = roles; this.mfa = mfa; this.sessions = sessions; this.sessionRepo = sessionRepo; this.attempts = attempts;
        this.encoder = encoder; this.policy = policy; this.cipher = cipher; this.totp = totp; this.audit = audit;
        this.events = events; this.stores = stores; this.props = props; this.clock = clock;
        this.dummyHash = encoder.encode("dummy-password-for-timing-equalisation");
    }

    public static String normalizeEmail(String email) { return email == null ? "" : email.trim().toLowerCase(Locale.ROOT); }

    // ---------------------------------------------------------------- login
    @Transactional(noRollbackFor = ApiException.class)
    public LoginResult login(String rawEmail, String password, String ip, String userAgent) {
        UUID storeId = stores.defaultStore().id();
        String email = normalizeEmail(rawEmail);

        if (attempts.isThrottled(storeId, email)) {
            encoder.matches(password, dummyHash);                       // equalise timing
            attempts.record(storeId, email, ip, "THROTTLED");
            events.record("LOGIN_THROTTLED", "WARNING", null, ip, Map.of());
            throw BAD_CREDS;
        }
        Optional<UserAccount> found = users.findByStoreIdAndEmail(storeId, email);
        boolean ok = encoder.matches(password, found.map(UserAccount::getPasswordHash).orElse(dummyHash));
        if (found.isEmpty() || !found.get().isActive() || !ok) {
            attempts.record(storeId, email, ip, "BAD_CREDENTIALS");
            events.record("LOGIN_FAILED", "INFO", found.map(UserAccount::getId).orElse(null), ip, Map.of());
            throw BAD_CREDS;
        }
        UserAccount user = found.get();
        attempts.record(storeId, email, ip, "SUCCESS");
        user.markLogin(clock.instant());
        users.save(user);
        SessionState state = initialState(user);
        var issued = sessions.issue(user, state, null, ip, userAgent);
        audit.record(user.getId(), user.getEmail(), "ADMIN_LOGIN", "user", user.getId().toString(), Map.of("state", state.name()));
        return new LoginResult(issued, state);
    }

    private SessionState initialState(UserAccount user) {
        if (user.isMustChangePassword()) return SessionState.PENDING_PASSWORD_CHANGE;
        return afterPassword(user);
    }

    private SessionState afterPassword(UserAccount user) {
        if (smsOtp.enabled()) {                                        // SMS replaces the authenticator app: every staff sign-in needs a fresh code
            if (user.getPhoneEnc() == null) throw ApiException.forbidden("PHONE_REQUIRED", "No phone number is registered for this account. Ask the owner to add one.");
            return SessionState.PENDING_MFA_VERIFY;
        }
        boolean required = roles.grantsOf(user.getStoreId(), user.getId()).mfaRequired();
        boolean enrolled = mfa.find(user.getStoreId(), user.getId()).map(MfaRepository.MfaRow::confirmed).orElse(false);
        if (enrolled) return SessionState.PENDING_MFA_VERIFY;
        return required ? SessionState.PENDING_MFA_ENROLL : SessionState.ACTIVE;
    }

    // ---------------------------------------------------------------- password change
    @Transactional(noRollbackFor = ApiException.class)
    public LoginResult changePassword(AdminPrincipal p, String current, String next) {
        UserAccount user = users.findByStoreIdAndId(p.storeId(), p.userId()).orElseThrow(() -> ApiException.notFound("User"));
        if (!encoder.matches(current, user.getPasswordHash())) {
            attempts.record(p.storeId(), user.getEmail(), null, "BAD_CREDENTIALS");
            throw ApiException.forbidden("INVALID_CREDENTIALS", "Current password is incorrect");
        }
        policy.validate(next, user.getEmail());
        SessionState state = p.state() == SessionState.PENDING_PASSWORD_CHANGE ? afterPassword(user) : p.state();     // may refuse (no phone) BEFORE anything is changed
        if (encoder.matches(next, user.getPasswordHash())) throw ApiException.badRequest("WEAK_PASSWORD", "New password must differ from the current one");
        user.setPassword(encoder.encode(next), false, clock.instant());
        users.save(user);
        sessions.revokeAllForUser(p.storeId(), p.userId(), "PASSWORD_CHANGED", p.sessionId());
        audit.record(p.userId(), p.email(), "PASSWORD_CHANGED", "user", p.userId().toString(), Map.of());
        // Re-evaluate: a session stuck in PENDING_PASSWORD_CHANGE moves on; an ACTIVE session keeps its state.
        AdminSession currentSession = sessionOf(p);
        var issued = sessions.rotate(currentSession, user, state,
                state == SessionState.ACTIVE ? p.mfaVerifiedAt() : null, "ROTATED_PASSWORD_CHANGE");
        return new LoginResult(issued, state);
    }

    // ---------------------------------------------------------------- MFA
    @Transactional
    public EnrolStart enrolStart(AdminPrincipal p) {
        if (smsOtp.enabled()) throw ApiException.conflict("MFA_METHOD_SMS", "This shop uses SMS codes; authenticator enrolment is not available");
        if (mfa.find(p.storeId(), p.userId()).map(MfaRepository.MfaRow::confirmed).orElse(false))
            throw ApiException.conflict("MFA_ALREADY_ENROLLED", "MFA is already enrolled");
        String secret = totp.newSecret();
        mfa.upsertUnconfirmed(p.storeId(), p.userId(), cipher.encrypt(secret, aad(p.userId())));
        return new EnrolStart(secret, totp.otpAuthUri(secret, p.email()));
    }

    @Transactional(noRollbackFor = ApiException.class)
    public EnrolDone enrolConfirm(AdminPrincipal p, String code) {
        if (smsOtp.enabled()) throw ApiException.conflict("MFA_METHOD_SMS", "This shop uses SMS codes; authenticator enrolment is not available");
        var row = mfa.find(p.storeId(), p.userId()).filter(r -> !r.confirmed())
                .orElseThrow(() -> ApiException.conflict("MFA_NOT_STARTED", "Start MFA enrolment first"));
        String secret = cipher.decrypt(row.secretEnc(), aad(p.userId()));
        OptionalLong step = totp.verify(secret, code, row.lastUsedStep());
        if (step.isEmpty() || !mfa.consumeStep(p.storeId(), p.userId(), step.getAsLong(), true)) {
            failMfa(p);
            throw ApiException.badRequest("MFA_BAD_CODE", "Invalid code");
        }
        List<String> codes = new ArrayList<>();
        List<byte[]> hashes = new ArrayList<>();
        for (int i = 0; i < 8; i++) { String c = newRecoveryCode(); codes.add(c); hashes.add(Hashing.sha256(c)); }
        mfa.replaceRecoveryCodes(p.storeId(), p.userId(), hashes);
        UserAccount user = users.findByStoreIdAndId(p.storeId(), p.userId()).orElseThrow();
        var issued = sessions.rotate(sessionOf(p), user, SessionState.ACTIVE, clock.instant(), "ROTATED_MFA_ENROLLED");
        audit.record(p.userId(), p.email(), "MFA_ENROLLED", "user", p.userId().toString(), Map.of());
        return new EnrolDone(issued, codes);
    }

    /** Verify a TOTP or recovery code. For PENDING_MFA_VERIFY it activates a NEW session; for ACTIVE it refreshes step-up freshness. */
    @Transactional(noRollbackFor = ApiException.class)
    public LoginResult verifyMfa(AdminPrincipal p, String code, String recoveryCode) {
        UserAccount user = users.findByStoreIdAndId(p.storeId(), p.userId()).orElseThrow(() -> ApiException.notFound("User"));
        if (attempts.isThrottled(p.storeId(), user.getEmail())) {
            sessions.revoke(p.storeId(), p.sessionId(), "MFA_THROTTLED");
            events.record("MFA_THROTTLED", "WARNING", p.userId(), null, Map.of());
            throw BAD_CREDS;
        }
        boolean good = false;
        if (smsOtp.enabled()) {
            good = smsOtp.verify(user, code);                           // recovery codes and authenticator codes do not apply while SMS is the second factor
        } else if (recoveryCode != null && !recoveryCode.isBlank()) {
            good = mfa.consumeRecoveryCode(p.storeId(), p.userId(), Hashing.sha256(recoveryCode.trim().toUpperCase(Locale.ROOT)));
            if (good) {
                events.record("MFA_RECOVERY_CODE_USED", "HIGH", p.userId(), null, Map.of());
                audit.record(p.userId(), p.email(), "MFA_RECOVERY_CODE_USED", "user", p.userId().toString(), Map.of());
            }
        } else if (code != null) {
            var row = mfa.find(p.storeId(), p.userId()).filter(MfaRepository.MfaRow::confirmed).orElse(null);
            if (row != null) {
                OptionalLong step = totp.verify(cipher.decrypt(row.secretEnc(), aad(p.userId())), code, row.lastUsedStep());
                good = step.isPresent() && mfa.consumeStep(p.storeId(), p.userId(), step.getAsLong(), false);   // single use
            }
        }
        if (!good) {
            failMfa(p);
            throw ApiException.badRequest("MFA_BAD_CODE", "Invalid code");
        }
        Instant now = clock.instant();
        AdminSession s = sessionOf(p);
        if (p.state() == SessionState.ACTIVE) {                       // step-up
            s.markMfaVerified(now);
            audit.record(p.userId(), p.email(), "MFA_STEP_UP", "user", p.userId().toString(), Map.of());
            return new LoginResult(null, SessionState.ACTIVE);
        }
        var issued = sessions.rotate(s, user, SessionState.ACTIVE, now, "ROTATED_MFA_VERIFIED");
        attempts.record(p.storeId(), user.getEmail(), null, "SUCCESS");
        audit.record(p.userId(), p.email(), "MFA_VERIFIED", "user", p.userId().toString(), Map.of());
        return new LoginResult(issued, SessionState.ACTIVE);
    }

    /** Sends (or, within the cooldown, reports) the SMS code for a pending sign-in or a step-up. Needs only the current session; the phone number is never taken from the request. */
    @Transactional(noRollbackFor = ApiException.class)
    public SmsOtpService.Sent sendOtp(AdminPrincipal p) {
        UserAccount user = users.findByStoreIdAndId(p.storeId(), p.userId()).orElseThrow(() -> ApiException.notFound("User"));
        if (attempts.isThrottled(p.storeId(), user.getEmail())) {
            sessions.revoke(p.storeId(), p.sessionId(), "MFA_THROTTLED");
            throw BAD_CREDS;
        }
        var sent = smsOtp.send(user);
        audit.record(p.userId(), p.email(), "SMS_OTP_SENT", "user", p.userId().toString(), Map.of("purpose", p.state() == SessionState.ACTIVE ? "STEP_UP" : "LOGIN"));
        return sent;
    }

    private void failMfa(AdminPrincipal p) {
        UserAccount user = users.findByStoreIdAndId(p.storeId(), p.userId()).orElseThrow();
        attempts.record(p.storeId(), user.getEmail(), null, "MFA_BAD_CODE");
        events.record("MFA_FAILED", "WARNING", p.userId(), null, Map.of());
        AdminSession s = sessionOf(p);
        if (s.incrementMfaFailures() >= MAX_MFA_FAILURES_PER_SESSION) s.revoke("MFA_TOO_MANY_FAILURES", clock.instant());
    }

    @Transactional
    public void logout(AdminPrincipal p) {
        sessions.revoke(p.storeId(), p.sessionId(), "LOGOUT");
        audit.record(p.userId(), p.email(), "ADMIN_LOGOUT", "user", p.userId().toString(), Map.of());
    }

    // ---------------------------------------------------------------- helpers
    private AdminSession sessionOf(AdminPrincipal p) {
        return sessionRepo.findById(p.sessionId()).filter(x -> x.getStoreId().equals(p.storeId()))
                .orElseThrow(() -> ApiException.unauthorized("SESSION_INVALID", "Session no longer valid"));
    }

    private String newRecoveryCode() {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 10; i++) {
            if (i == 5) sb.append('-');
            sb.append(RECOVERY_ALPHABET.charAt(random.nextInt(RECOVERY_ALPHABET.length())));
        }
        return sb.toString();
    }

    private static String aad(UUID userId) { return "user_mfa:" + userId; }
}
