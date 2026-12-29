package com.freshmart.identity;

import com.freshmart.security.TotpService;
import com.freshmart.support.*;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.MvcResult;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Duration;
import java.util.List;

import static com.freshmart.support.Api.cookieOf;
import static com.freshmart.support.Api.json;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class AuthFlowIT extends IntegrationTest {
    @Autowired TestUsers users;
    @Autowired TotpService totp;
    Api api;

    @BeforeEach void init() { api = new Api(mvc, clock, totp); }

    private static long count(String sql) throws Exception {
        try (Connection c = TestInfra.adminConnection(); Statement st = c.createStatement(); ResultSet rs = st.executeQuery(sql)) { rs.next(); return rs.getLong(1); }
    }

    @Test void postWithoutCsrfTokenIsRejected() throws Exception {
        mvc.perform(post("/api/v1/auth/login").contentType("application/json").content("{\"email\":\"a@b.co\",\"password\":\"x\"}"))
                .andExpect(status().isForbidden());
    }

    @Test void unknownUserAndWrongPasswordAreIndistinguishable() throws Exception {
        var u = users.create("ORDER_STAFF", false);
        MvcResult wrong = api.login(u.email(), "definitely-wrong-password").andExpect(status().isUnauthorized()).andReturn();
        MvcResult unknown = api.login("nobody-" + System.nanoTime() + "@test.example", "definitely-wrong-password").andExpect(status().isUnauthorized()).andReturn();
        assertThat(json(wrong, "$.code")).isEqualTo(json(unknown, "$.code")).isEqualTo("UNAUTHENTICATED".equals("") ? "" : "INVALID_CREDENTIALS");
        assertThat(wrong.getResponse().getContentAsString()).isEqualTo(unknown.getResponse().getContentAsString().replace(json(unknown, "$.requestId"), json(wrong, "$.requestId")));
    }

    @Test void nonMfaStaffGetsActiveSessionWithSecureCookieAndCanLogOut() throws Exception {
        var u = users.create("ORDER_STAFF", false);
        MvcResult r = api.login(u.email(), u.password()).andExpect(status().isOk()).andReturn();
        assertThat(json(r, "$.state")).isEqualTo("ACTIVE");
        String header = r.getResponse().getHeaders("Set-Cookie").stream().filter(h -> h.startsWith("FM_SESSION=")).findFirst().orElseThrow();
        assertThat(header).contains("HttpOnly").contains("Secure").contains("SameSite=Strict").contains("Path=/");
        String cookie = cookieOf(r);
        api.get("/api/v1/auth/me", cookie).andExpect(status().isOk());
        api.post("/api/v1/auth/logout", cookie, null).andExpect(status().isOk());
        api.get("/api/v1/auth/me", cookie).andExpect(status().isUnauthorized());     // revoked server-side
    }

    @Test void ownerMustEnrolMfaAndCannotUseTheApiBeforeThat() throws Exception {
        var u = users.create("OWNER", false);
        MvcResult login = api.login(u.email(), u.password()).andExpect(status().isOk()).andReturn();
        assertThat(json(login, "$.state")).isEqualTo("PENDING_MFA_ENROLL");
        String pending = cookieOf(login);
        api.get("/api/v1/auth/me", pending).andExpect(status().isForbidden());
        api.get("/api/v1/admin/users", pending).andExpect(status().isForbidden());
        api.get("/actuator/metrics", pending).andExpect(status().isForbidden());

        MvcResult start = api.post("/api/v1/auth/mfa/enroll/start", pending, null).andExpect(status().isOk()).andReturn();
        String secret = json(start, "$.secret");
        assertThat(json(start, "$.otpAuthUri")).startsWith("otpauth://totp/");
        api.post("/api/v1/auth/mfa/enroll/confirm", pending, "{\"code\":\"000000\"}").andExpect(status().isBadRequest());

        MvcResult done = api.post("/api/v1/auth/mfa/enroll/confirm", pending, "{\"code\":\"" + api.currentCode(secret) + "\"}")
                .andExpect(status().isOk()).andReturn();
        List<?> codes = com.jayway.jsonpath.JsonPath.read(done.getResponse().getContentAsString(), "$.recoveryCodes");
        assertThat(codes).hasSize(8);
        String active = cookieOf(done);
        assertThat(active).isNotEqualTo(pending);
        api.get("/api/v1/auth/me", pending).andExpect(status().isUnauthorized());         // session fixation defence
        api.get("/api/v1/auth/me", active).andExpect(status().isOk());

        // The secret must be stored encrypted, never in clear.
        assertThat(count("SELECT count(*) FROM user_mfa WHERE secret_enc LIKE '%" + secret + "%' OR secret_enc NOT LIKE 'v1:%'")).isZero();
    }

    @Test void mfaIsRequiredForFinanceStaffToo() throws Exception {
        var u = users.create("FINANCE_STAFF", false);
        assertThat(json(api.login(u.email(), u.password()).andReturn(), "$.state")).isEqualTo("PENDING_MFA_ENROLL");
    }

    @Test void enrolledUserMustVerifyAndCodesAreSingleUse() throws Exception {
        var u = users.create("OWNER", true);
        MvcResult login = api.login(u.email(), u.password()).andReturn();
        assertThat(json(login, "$.state")).isEqualTo("PENDING_MFA_VERIFY");
        String pending = cookieOf(login);
        api.get("/api/v1/auth/me", pending).andExpect(status().isForbidden());
        api.post("/api/v1/auth/mfa/verify", pending, "{\"code\":\"123456\"}").andExpect(status().isBadRequest());
        String code = api.currentCode(u.mfaSecret());
        MvcResult ok = api.post("/api/v1/auth/mfa/verify", pending, "{\"code\":\"" + code + "\"}").andExpect(status().isOk()).andReturn();
        api.get("/api/v1/auth/me", cookieOf(ok)).andExpect(status().isOk());
        // replay of the same code on a fresh login must fail
        String again = cookieOf(api.login(u.email(), u.password()).andReturn());
        api.post("/api/v1/auth/mfa/verify", again, "{\"code\":\"" + code + "\"}").andExpect(status().isBadRequest());
    }

    @Test void sessionIsRevokedAfterTooManyMfaFailures() throws Exception {
        var u = users.create("OWNER", true);
        String pending = cookieOf(api.login(u.email(), u.password()).andReturn());
        for (int i = 0; i < 5; i++) api.post("/api/v1/auth/mfa/verify", pending, "{\"code\":\"11111" + i + "\"}");
        api.post("/api/v1/auth/mfa/verify", pending, "{\"code\":\"" + api.currentCode(u.mfaSecret()) + "\"}").andExpect(status().isUnauthorized());
    }

    @Test void recoveryCodeWorksOnceAndIsSecurityLogged() throws Exception {
        var u = users.create("OWNER", false);
        String pending = cookieOf(api.login(u.email(), u.password()).andReturn());
        String secret = json(api.post("/api/v1/auth/mfa/enroll/start", pending, null).andReturn(), "$.secret");
        MvcResult done = api.post("/api/v1/auth/mfa/enroll/confirm", pending, "{\"code\":\"" + api.currentCode(secret) + "\"}").andReturn();
        String recovery = ((List<?>) com.jayway.jsonpath.JsonPath.read(done.getResponse().getContentAsString(), "$.recoveryCodes")).get(0).toString();
        String p2 = cookieOf(api.login(u.email(), u.password()).andReturn());
        api.post("/api/v1/auth/mfa/verify", p2, "{\"recoveryCode\":\"" + recovery + "\"}").andExpect(status().isOk());
        String p3 = cookieOf(api.login(u.email(), u.password()).andReturn());
        api.post("/api/v1/auth/mfa/verify", p3, "{\"recoveryCode\":\"" + recovery + "\"}").andExpect(status().isBadRequest());
        assertThat(count("SELECT count(*) FROM security_events WHERE event_type='MFA_RECOVERY_CODE_USED' AND actor_user_id='" + u.id() + "'")).isEqualTo(1);
    }

    @Test void repeatedFailuresThrottleEvenTheCorrectPassword() throws Exception {
        var u = users.create("ORDER_STAFF", false);
        for (int i = 0; i < 5; i++) api.login(u.email(), "wrong-password-" + i).andExpect(status().isUnauthorized());
        api.login(u.email(), u.password()).andExpect(status().isUnauthorized());      // locked out
        assertThat(count("SELECT count(*) FROM security_events WHERE event_type='LOGIN_THROTTLED'")).isPositive();
        clock.advance(Duration.ofMinutes(16));                                         // window passes: safe automatic recovery
        api.login(u.email(), u.password()).andExpect(status().isOk());
    }

    @Test void temporaryPasswordForcesChangeBeforeAnythingElse() throws Exception {
        var u = users.create(List.of("ORDER_STAFF"), false, true);
        MvcResult login = api.login(u.email(), u.password()).andReturn();
        assertThat(json(login, "$.state")).isEqualTo("PENDING_PASSWORD_CHANGE");
        String c = cookieOf(login);
        api.get("/api/v1/auth/me", c).andExpect(status().isForbidden());
        api.post("/api/v1/auth/password", c, "{\"currentPassword\":\"" + u.password() + "\",\"newPassword\":\"short\"}").andExpect(status().isBadRequest());
        MvcResult changed = api.post("/api/v1/auth/password", c,
                "{\"currentPassword\":\"" + u.password() + "\",\"newPassword\":\"A-brand-new-long-passphrase-42\"}").andExpect(status().isOk()).andReturn();
        assertThat(json(changed, "$.state")).isEqualTo("ACTIVE");
        api.get("/api/v1/auth/me", cookieOf(changed)).andExpect(status().isOk());
        api.login(u.email(), u.password()).andExpect(status().isUnauthorized());      // old password dead
    }

    @Test void idleAndAbsoluteTimeoutsExpireSessions() throws Exception {
        var u = users.create("ORDER_STAFF", false);
        String c = api.fullLogin(u);
        clock.advance(Duration.ofMinutes(29));
        api.get("/api/v1/auth/me", c).andExpect(status().isOk());                      // activity refreshes idle timer
        clock.advance(Duration.ofMinutes(29));
        api.get("/api/v1/auth/me", c).andExpect(status().isOk());
        clock.advance(Duration.ofMinutes(31));
        api.get("/api/v1/auth/me", c).andExpect(status().isUnauthorized());            // idle > 30 min
        String c2 = api.fullLogin(u);
        for (int i = 0; i < 25; i++) { clock.advance(Duration.ofMinutes(29)); api.get("/api/v1/auth/me", c2); }
        api.get("/api/v1/auth/me", c2).andExpect(status().isUnauthorized());           // absolute 12 h cap despite activity
    }

    @Test void forgedOrMalformedCookiesAreRejected() throws Exception {
        for (String bad : List.of("garbage", "00000000-0000-0000-0000-000000000000.AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA", "' OR 1=1 --")) {
            mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/v1/auth/me")
                    .cookie(new Cookie("FM_SESSION", bad))).andExpect(status().isUnauthorized());
        }
    }

    @Test void secretsNeverAppearInAuditOrSecurityLogs() throws Exception {
        var u = users.create("ORDER_STAFF", false);
        api.login(u.email(), "Wrong-Password-Leak-Check-1");
        api.login(u.email(), u.password());
        assertThat(count("SELECT count(*) FROM audit_logs WHERE details::text ILIKE '%Wrong-Password-Leak%' OR details::text LIKE '%" + TestUsers.PASSWORD + "%'")).isZero();
        assertThat(count("SELECT count(*) FROM security_events WHERE details::text ILIKE '%Wrong-Password-Leak%' OR details::text LIKE '%" + TestUsers.PASSWORD + "%'")).isZero();
        // Only the account THIS test created: the database is shared, and other tests insert deliberately fake users ('x' hashes) to test tenant isolation.
        assertThat(count("SELECT count(*) FROM users WHERE id = '" + u.id() + "' AND password_hash NOT LIKE '$argon2id$%'")).isZero();
        assertThat(count("SELECT count(*) FROM users WHERE id = '" + u.id() + "' AND password_hash LIKE '$argon2id$%'")).isEqualTo(1);
    }
}
