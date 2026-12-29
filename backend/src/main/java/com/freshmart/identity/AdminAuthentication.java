package com.freshmart.identity;

import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;

import java.util.ArrayList;
import java.util.List;

public class AdminAuthentication extends AbstractAuthenticationToken {
    private final AdminPrincipal principal;

    public AdminAuthentication(AdminPrincipal p) {
        super(authorities(p));
        this.principal = p;
        setAuthenticated(true);
    }

    private static List<SimpleGrantedAuthority> authorities(AdminPrincipal p) {
        List<SimpleGrantedAuthority> a = new ArrayList<>();
        if (p.isActive()) {
            a.add(new SimpleGrantedAuthority("SESSION_ACTIVE"));
            p.roles().forEach(r -> a.add(new SimpleGrantedAuthority("ROLE_" + r)));
            p.permissions().forEach(x -> a.add(new SimpleGrantedAuthority(x)));
        } else {
            a.add(new SimpleGrantedAuthority(p.state().name()));   // e.g. PENDING_MFA_VERIFY, nothing else
        }
        return a;
    }

    @Override public Object getCredentials() { return ""; }
    @Override public AdminPrincipal getPrincipal() { return principal; }
    @Override public String getName() { return principal.email(); }
}
