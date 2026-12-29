package com.freshmart.identity;

import com.freshmart.common.Hashing;
import com.freshmart.common.AppProperties;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Opaque, DB-backed sessions. The cookie is "&lt;storeId&gt;.&lt;256-bit random&gt;". Only SHA-256(cookie) is stored, so a database
 * leak does not yield usable tokens. The storeId prefix lets us bind the tenant context BEFORE the lookup so RLS applies to it too.
 * Every privilege change issues a NEW token (session-fixation defence) and revokes the old one.
 */
@Service
public class SessionService {
    public static final String COOKIE_NAME = "FM_SESSION";
    private static final UUID NIL = new UUID(0L, 0L);
    private static final Pattern FORMAT = Pattern.compile("^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}\\.[A-Za-z0-9_-]{43}$");
    private final SecureRandom random = new SecureRandom();
    private final AdminSessionRepository sessions;
    private final UserRepository users;
    private final RoleDirectory roles;
    private final AppProperties props;
    private final Clock clock;

    public SessionService(AdminSessionRepository sessions, UserRepository users, RoleDirectory roles, AppProperties props, Clock clock) {
        this.sessions = sessions;
        this.users = users;
        this.roles = roles;
        this.props = props;
        this.clock = clock;
    }

    public record Issued(String cookieValue, AdminSession session) {}

    /** @return the store id embedded in a well-formed cookie, so the caller can bind tenant context before lookup. */
    public static Optional<UUID> storeIdOf(String cookieValue) {
        if (cookieValue == null || !FORMAT.matcher(cookieValue).matches()) return Optional.empty();
        return Optional.of(UUID.fromString(cookieValue.substring(0, 36)));
    }

    @Transactional
    public Issued issue(UserAccount user, SessionState state, Instant mfaVerifiedAt, String ip, String userAgent) {
        byte[] secret = new byte[32];
        random.nextBytes(secret);
        String cookie = user.getStoreId() + "." + Base64.getUrlEncoder().withoutPadding().encodeToString(secret);
        Instant now = clock.instant();
        AdminSession s = new AdminSession(user.getStoreId(), user.getId(), Hashing.sha256(cookie), state, now,
                now.plus(props.security().sessionAbsoluteTimeout()), mfaVerifiedAt, ip, userAgent);
        sessions.save(s);
        return new Issued(cookie, s);
    }

    /** Replace a session by a fresh one in a new state (rotation). */
    @Transactional
    public Issued rotate(AdminSession old, UserAccount user, SessionState newState, Instant mfaVerifiedAt, String reason) {
        old.revoke(reason, clock.instant());
        sessions.save(old);
        return issue(user, newState, mfaVerifiedAt, old.getIp(), old.getUserAgent());
    }

    @Transactional
    public Optional<AdminPrincipal> authenticate(String cookieValue) {
        if (storeIdOf(cookieValue).isEmpty()) return Optional.empty();
        Optional<AdminSession> found = sessions.findByTokenHash(Hashing.sha256(cookieValue));
        if (found.isEmpty()) return Optional.empty();
        AdminSession s = found.get();
        Instant now = clock.instant();
        if (s.getRevokedAt() != null || !now.isBefore(s.getExpiresAt())
                || Duration.between(s.getLastSeenAt(), now).compareTo(props.security().sessionIdleTimeout()) > 0) {
            return Optional.empty();
        }
        Optional<UserAccount> u = users.findByStoreIdAndId(s.getStoreId(), s.getUserId());
        if (u.isEmpty() || !u.get().isActive()) return Optional.empty();
        if (Duration.between(s.getLastSeenAt(), now).getSeconds() >= 60) s.touch(now);   // limit write amplification
        var g = roles.grantsOf(s.getStoreId(), s.getUserId());
        return Optional.of(new AdminPrincipal(u.get().getId(), s.getStoreId(), u.get().getEmail(), u.get().getDisplayName(),
                g.roles(), g.permissions(), s.getId(), s.getState(), s.getMfaVerifiedAt()));
    }

    @Transactional
    public void revoke(UUID storeId, UUID sessionId, String reason) {
        sessions.findById(sessionId).filter(s -> s.getStoreId().equals(storeId))
                .ifPresent(s -> { s.revoke(reason, clock.instant()); sessions.save(s); });
    }

    @Transactional
    public int revokeAllForUser(UUID storeId, UUID userId, String reason, UUID exceptSessionId) {
        return sessions.revokeAll(storeId, userId, reason, clock.instant(), exceptSessionId == null ? NIL : exceptSessionId);
    }
}
