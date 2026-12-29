package com.freshmart.security;

import com.freshmart.common.ApiException;
import org.springframework.stereotype.Component;

import java.util.Locale;
import java.util.Set;

/** Length-first policy (NIST SP 800-63B style): 12..128 chars, not trivially guessable, not derived from the account email. */
@Component
public class PasswordPolicy {
    private static final Set<String> COMMON = Set.of("password1234", "123456789012", "qwertyuiop12", "administrator",
            "welcome12345", "changeme1234", "letmein12345", "freshmart1234", "passw0rd1234", "iloveyou1234");

    public void validate(String password, String email) {
        if (password == null || password.length() < 12) throw weak("Password must be at least 12 characters");
        if (password.length() > 128) throw weak("Password must be at most 128 characters");
        String lower = password.toLowerCase(Locale.ROOT);
        if (COMMON.contains(lower)) throw weak("Password is too common");
        if (password.chars().distinct().count() < 6) throw weak("Password has too little variety");
        if (email != null && !email.isBlank()) {
            String local = email.toLowerCase(Locale.ROOT).split("@")[0];
            if (local.length() >= 4 && lower.contains(local)) throw weak("Password must not contain your email name");
        }
    }

    private static ApiException weak(String msg) { return ApiException.badRequest("WEAK_PASSWORD", msg); }
}
