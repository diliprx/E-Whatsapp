package com.freshmart.identity;

import com.freshmart.common.AppProperties;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.http.ResponseCookie;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.*;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/v1/auth")
public class AuthController {
    public record LoginRequest(@NotBlank @Size(max = 254) String email, @NotBlank @Size(max = 128) String password) {}
    public record CodeRequest(@Size(max = 16) String code, @Size(max = 16) String recoveryCode) {}
    public record PasswordRequest(@NotBlank @Size(max = 128) String currentPassword, @NotBlank @Size(max = 128) String newPassword) {}

    private final AuthService auth;
    private final AppProperties props;

    public AuthController(AuthService auth, AppProperties props) { this.auth = auth; this.props = props; }

    /** SPA calls this first; it also (re)issues the XSRF-TOKEN cookie. Login itself is CSRF-protected too. */
    @GetMapping("/csrf")
    public Map<String, String> csrf(CsrfToken token) {
        return Map.of("headerName", token.getHeaderName(), "token", token.getToken());
    }

    @PostMapping("/login")
    public Map<String, Object> login(@Valid @RequestBody LoginRequest req, HttpServletRequest http, HttpServletResponse res) {
        var r = auth.login(req.email(), req.password(), http.getRemoteAddr(), http.getHeader("User-Agent"));
        setCookie(res, r.session().cookieValue());
        return Map.of("state", r.state().name());
    }

    @PostMapping("/mfa/enroll/start")
    public Map<String, String> enrolStart(@AuthenticationPrincipal AdminPrincipal p) {
        var e = auth.enrolStart(p);
        return Map.of("secret", e.secret(), "otpAuthUri", e.otpAuthUri());
    }

    @PostMapping("/mfa/enroll/confirm")
    public Map<String, Object> enrolConfirm(@AuthenticationPrincipal AdminPrincipal p, @Valid @RequestBody CodeRequest req,
                                            HttpServletResponse res) {
        var d = auth.enrolConfirm(p, req.code());
        setCookie(res, d.session().cookieValue());
        return Map.of("state", "ACTIVE", "recoveryCodes", d.recoveryCodes());   // shown once
    }

    /** Sends the SMS code to the phone registered for the signed-in (or half signed-in) user. No body: the destination can never be chosen by the caller. */
    @PostMapping("/otp/send")
    public Map<String, Object> otpSend(@AuthenticationPrincipal AdminPrincipal p) {
        var s = auth.sendOtp(p);
        return Map.of("method", "SMS", "phoneHint", s.phoneHint(), "resendInSeconds", s.resendInSeconds());
    }

    @PostMapping("/mfa/verify")
    public Map<String, Object> verify(@AuthenticationPrincipal AdminPrincipal p, @Valid @RequestBody CodeRequest req,
                                      HttpServletResponse res) {
        var r = auth.verifyMfa(p, req.code(), req.recoveryCode());
        if (r.session() != null) setCookie(res, r.session().cookieValue());
        return Map.of("state", r.state().name());
    }

    @PostMapping("/password")
    public Map<String, Object> password(@AuthenticationPrincipal AdminPrincipal p, @Valid @RequestBody PasswordRequest req,
                                        HttpServletResponse res) {
        var r = auth.changePassword(p, req.currentPassword(), req.newPassword());
        setCookie(res, r.session().cookieValue());
        return Map.of("state", r.state().name());
    }

    @PostMapping("/logout")
    public Map<String, String> logout(@AuthenticationPrincipal AdminPrincipal p, HttpServletResponse res) {
        auth.logout(p);
        res.addHeader("Set-Cookie", ResponseCookie.from(SessionService.COOKIE_NAME, "").path("/").maxAge(0)
                .httpOnly(true).secure(props.security().cookieSecure()).sameSite("Strict").build().toString());
        return Map.of("status", "logged_out");
    }

    @GetMapping("/me")
    public Map<String, Object> me(@AuthenticationPrincipal AdminPrincipal p) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("userId", p.userId());
        m.put("email", p.email());
        m.put("displayName", p.displayName());
        m.put("roles", List.copyOf(p.roles()));
        m.put("permissions", List.copyOf(p.permissions()));
        m.put("mfaVerifiedAt", p.mfaVerifiedAt());
        return m;
    }

    private void setCookie(HttpServletResponse res, String value) {
        res.addHeader("Set-Cookie", ResponseCookie.from(SessionService.COOKIE_NAME, value).path("/").httpOnly(true)
                .secure(props.security().cookieSecure()).sameSite("Strict").build().toString());
    }
}
