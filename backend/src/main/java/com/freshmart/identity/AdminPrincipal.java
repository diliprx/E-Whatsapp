package com.freshmart.identity;

import java.time.Instant;
import java.util.Set;
import java.util.UUID;

/** Authenticated staff member bound to exactly one store. Built per request from the DB-backed session. */
public record AdminPrincipal(UUID userId, UUID storeId, String email, String displayName, Set<String> roles,
                             Set<String> permissions, UUID sessionId, SessionState state, Instant mfaVerifiedAt) {
    public boolean isActive() { return state == SessionState.ACTIVE; }
}
