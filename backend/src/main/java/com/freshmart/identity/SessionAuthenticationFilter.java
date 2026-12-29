package com.freshmart.identity;

import com.freshmart.store.StoreContext;
import com.freshmart.store.StoreService;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.Optional;
import java.util.UUID;

/**
 * Binds the tenant context for the whole request and authenticates the session cookie.
 * Tenant context comes from the SESSION (cookie prefix, then verified against the DB row under RLS) or, for anonymous
 * calls such as login, from the configured default store. It never comes from headers, query or body.
 */
public class SessionAuthenticationFilter extends OncePerRequestFilter {
    private final SessionService sessions;
    private final StoreService stores;

    public SessionAuthenticationFilter(SessionService sessions, StoreService stores) {
        this.sessions = sessions;
        this.stores = stores;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain)
            throws ServletException, IOException {
        try {
            UUID defaultStore = stores.defaultStore().id();
            String cookie = cookieValue(req);
            Optional<UUID> cookieStore = SessionService.storeIdOf(cookie);
            StoreContext.set(cookieStore.orElse(defaultStore));
            Optional<AdminPrincipal> principal = cookieStore.isPresent() ? sessions.authenticate(cookie) : Optional.empty();
            if (principal.isPresent()) {
                SecurityContextHolder.getContext().setAuthentication(new AdminAuthentication(principal.get()));
            } else {
                StoreContext.set(defaultStore);      // never keep a client-chosen tenant for an unauthenticated request
            }
            chain.doFilter(req, res);
        } finally {
            StoreContext.clear();
        }
    }

    private static String cookieValue(HttpServletRequest req) {
        if (req.getCookies() == null) return null;
        for (Cookie c : req.getCookies()) if (SessionService.COOKIE_NAME.equals(c.getName())) return c.getValue();
        return null;
    }
}
