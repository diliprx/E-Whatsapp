package com.freshmart.identity;

import com.freshmart.support.*;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MvcResult;

import java.time.Duration;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Staff sign-in with a password plus an SMS one-time code (the SMS provider is a fake; nothing is sent anywhere). */
@TestPropertySource(properties = "app.sms.enabled=true")
class StaffSmsOtpIT extends IntegrationTest {
    @Autowired TestUsers users;
    @Autowired TestDb db;
    @Autowired FakeSmsSender sms;
    @Autowired MutableClock clock;
    @Autowired com.freshmart.security.TotpService totp;
    Api api;

    @BeforeEach void init() { api = new Api(mvc, clock, totp); sms.fail(false); }
    @AfterEach void reset() { sms.fail(false); }

    private static String newPhone() { return "9" + String.format("%09d", Math.abs(System.nanoTime()) % 1_000_000_000L); }

    private record Login(String cookie, String state) {}

    private TestUsers.Account staff(String role, String phone) {
        var a = users.create(role, false);
        if (phone != null) users.setPhone(a.id(), phone);
        return a;
    }

    private Login login(TestUsers.Account a) throws Exception {
        MvcResult r = api.login(a.email(), a.password()).andExpect(status().isOk()).andReturn();
        return new Login(Api.cookieOf(r), Api.json(r, "$.state"));
    }

    private MvcResult send(String cookie) throws Exception { return api.post("/api/v1/auth/otp/send", cookie, "").andReturn(); }
    private MvcResult verify(String cookie, String code) throws Exception { return api.post("/api/v1/auth/mfa/verify", cookie, "{\"code\":\"" + code + "\"}").andReturn(); }
    private String code(String phone) { return sms.lastCode("91" + phone).orElseThrow(); }

    /** password -> SMS code -> ACTIVE session cookie. */
    private String signIn(TestUsers.Account a, String phone) throws Exception {
        Login l = login(a);
        assertThat(l.state()).isEqualTo("PENDING_MFA_VERIFY");
        assertThat(send(l.cookie()).getResponse().getStatus()).isEqualTo(200);
        MvcResult v = verify(l.cookie(), code(phone));
        assertThat(v.getResponse().getStatus()).isEqualTo(200);
        return Api.cookieOf(v);
    }

    @Test void everyLoginNeedsAFreshCodeSentToTheRegisteredPhone() throws Exception {
        String phone = newPhone();
        var a = staff("ORDER_STAFF", phone);
        Login l = login(a);
        assertThat(l.state()).isEqualTo("PENDING_MFA_VERIFY");                                        // even a role that never needed MFA before
        api.get("/api/v1/auth/me", l.cookie()).andExpect(status().isForbidden());                       // half signed-in: no access yet

        MvcResult s = send(l.cookie());
        assertThat(s.getResponse().getStatus()).isEqualTo(200);
        assertThat(Api.json(s, "$.method")).isEqualTo("SMS");
        assertThat(Api.json(s, "$.phoneHint")).endsWith(phone.substring(5)).doesNotContain(phone.substring(0, 5));
        assertThat(sms.to("91" + phone)).hasSize(1);
        assertThat(code(phone)).matches("\\d{6}");

        MvcResult v = verify(l.cookie(), code(phone));
        assertThat(v.getResponse().getStatus()).isEqualTo(200);
        api.get("/api/v1/auth/me", Api.cookieOf(v)).andExpect(status().isOk());

        // the next login needs a NEW code; yesterday's code is useless
        String used = code(phone);
        clock.advance(Duration.ofMinutes(1));
        Login l2 = login(a);
        assertThat(l2.state()).isEqualTo("PENDING_MFA_VERIFY");
        assertThat(verify(l2.cookie(), used).getResponse().getStatus()).isEqualTo(400);
    }

    @Test void aCodeWorksOnceOnlyAndOnlyForItsOwnAccount() throws Exception {
        String p1 = newPhone(), p2 = newPhone();
        var a = staff("ORDER_STAFF", p1);
        var b = staff("ORDER_STAFF", p2);
        Login la = login(a), lb = login(b);
        send(la.cookie()); send(lb.cookie());
        assertThat(verify(lb.cookie(), code(p1)).getResponse().getStatus()).isEqualTo(400);           // A's code does not open B's session
        assertThat(verify(la.cookie(), code(p1)).getResponse().getStatus()).isEqualTo(200);
        Login la2 = login(a);
        assertThat(verify(la2.cookie(), code(p1)).getResponse().getStatus()).isEqualTo(400);           // replay of the same code
    }

    @Test void wrongOrExpiredCodesAreRefused() throws Exception {
        String phone = newPhone();
        var a = staff("ORDER_STAFF", phone);
        Login l = login(a);
        send(l.cookie());
        String good = code(phone), wrong = good.equals("000000") ? "000001" : "000000";
        for (String bad : new String[]{wrong, "12345", "1234567", "abcdef"})                           // (5 wrong tries would end the session, see the next test)
            assertThat(verify(l.cookie(), bad).getResponse().getStatus()).as(bad).isEqualTo(400);
        clock.advance(Duration.ofMinutes(6));                                                          // the code lives 5 minutes
        assertThat(verify(l.cookie(), good).getResponse().getStatus()).isEqualTo(400);
    }

    @Test void tooManyWrongGuessesBurnTheCode() throws Exception {
        String phone = newPhone();
        var a = staff("ORDER_STAFF", phone);
        Login l = login(a);
        send(l.cookie());
        String good = code(phone), wrong = good.equals("000000") ? "000001" : "000000";
        for (int i = 0; i < 5; i++) verify(l.cookie(), wrong);
        assertThat(verify(l.cookie(), good).getResponse().getStatus()).isNotEqualTo(200);              // the right code no longer works: guessing is capped
        api.login(a.email(), a.password()).andExpect(status().isUnauthorized());                       // five failures also lock this account out of signing in for a while
        clock.advance(Duration.ofMinutes(16));
        Login again = login(a);                                                                        // afterwards a fresh login can request a fresh code
        assertThat(send(again.cookie()).getResponse().getStatus()).isEqualTo(200);
    }

    @Test void resendWithinTheCooldownDoesNotSendAnotherSms() throws Exception {
        String phone = newPhone();
        var a = staff("ORDER_STAFF", phone);
        Login l = login(a);
        send(l.cookie());
        String first = code(phone);
        MvcResult again = send(l.cookie());                                                            // a double tap or a page refresh
        assertThat(again.getResponse().getStatus()).isEqualTo(200);
        assertThat(Integer.parseInt(Api.json(again, "$.resendInSeconds"))).isBetween(1, 30);
        assertThat(sms.to("91" + phone)).hasSize(1);

        clock.advance(Duration.ofSeconds(31));
        send(l.cookie());
        assertThat(sms.to("91" + phone)).hasSize(2);
        assertThat(verify(l.cookie(), first.equals(code(phone)) ? "000000" : first).getResponse().getStatus()).isEqualTo(400);   // the older code was cancelled
        assertThat(verify(l.cookie(), code(phone)).getResponse().getStatus()).isEqualTo(200);
    }

    @Test void sendingIsCappedPerUserPerHour() throws Exception {
        String phone = newPhone();
        var a = staff("ORDER_STAFF", phone);
        Login l = login(a);
        for (int i = 0; i < 6; i++) { assertThat(send(l.cookie()).getResponse().getStatus()).as("send " + i).isEqualTo(200); clock.advance(Duration.ofSeconds(31)); }
        assertThat(send(l.cookie()).getResponse().getStatus()).isEqualTo(429);
        assertThat(sms.to("91" + phone)).hasSize(6);
    }

    @Test void anAccountWithoutAPhoneCannotSignInAndSaysWhy() throws Exception {
        var a = staff("ORDER_STAFF", null);
        MvcResult r = api.login(a.email(), a.password()).andReturn();
        assertThat(r.getResponse().getStatus()).isEqualTo(403);
        assertThat(Api.json(r, "$.code")).isEqualTo("PHONE_REQUIRED");
        assertThat(Api.cookieOf(r)).isNull();
    }

    @Test void aProviderFailureIsReportedAndLeavesNoUsableCode() throws Exception {
        String phone = newPhone();
        var a = staff("ORDER_STAFF", phone);
        Login l = login(a);
        sms.fail(true);
        MvcResult s = send(l.cookie());
        assertThat(s.getResponse().getStatus()).isEqualTo(502);
        assertThat(Api.json(s, "$.code")).isEqualTo("SMS_SEND_FAILED");
        assertThat(s.getResponse().getContentAsString()).doesNotContain(phone);
        sms.fail(false);
        clock.advance(Duration.ofSeconds(31));
        assertThat(send(l.cookie()).getResponse().getStatus()).isEqualTo(200);
        assertThat(verify(l.cookie(), code(phone)).getResponse().getStatus()).isEqualTo(200);
    }

    @Test void authenticatorAndRecoveryCodesDoNotApplyWhileSmsIsTheSecondFactor() throws Exception {
        String phone = newPhone();
        var a = users.create("OWNER", true);                                                           // has a confirmed authenticator
        users.setPhone(a.id(), phone);
        Login l = login(a);
        assertThat(l.state()).isEqualTo("PENDING_MFA_VERIFY");
        assertThat(verify(l.cookie(), api.currentCode(a.mfaSecret())).getResponse().getStatus()).isEqualTo(400);
        assertThat(api.post("/api/v1/auth/mfa/verify", l.cookie(), "{\"recoveryCode\":\"AAAAA-BBBBB\"}").andReturn().getResponse().getStatus()).isEqualTo(400);
    }

    @Test void sendingNeedsASessionAndEnrolmentIsClosed() throws Exception {
        api.post("/api/v1/auth/otp/send", null, "").andExpect(status().isUnauthorized());
        String phone = newPhone();
        String cookie = signIn(staff("OWNER", phone), phone);
        api.post("/api/v1/auth/mfa/enroll/start", cookie, "").andExpect(status().isForbidden());       // wrong state for an ACTIVE session
    }

    @Test void codesAndPhonesAreNotStoredInTheClear() throws Exception {
        String phone = newPhone();
        var a = staff("ORDER_STAFF", phone);
        send(login(a).cookie());
        assertThat(db.one("SELECT octet_length(code_hash) FROM sms_otps WHERE user_id=? ORDER BY created_at DESC LIMIT 1", Integer.class, a.id())).isEqualTo(32);
        assertThat(db.one("SELECT phone_enc FROM users WHERE id=?", String.class, a.id())).doesNotContain(phone);
    }

    @Test void stepUpUsesANewSmsCodeAndOwnersManageStaffPhones() throws Exception {
        String ownerPhone = newPhone();
        var owner = staff("OWNER", ownerPhone);
        String cookie = signIn(owner, ownerPhone);

        String staffPhone = newPhone();
        String body = "{\"email\":\"new-" + UUID.randomUUID().toString().substring(0, 8) + "@test.example\",\"displayName\":\"New Staff\",\"temporaryPassword\":\"Tmp-" + UUID.randomUUID() + "-aB9\",\"roles\":[\"ORDER_STAFF\"],\"phone\":\"" + staffPhone + "\"}";
        MvcResult created = api.post("/api/v1/admin/users", cookie, body).andReturn();
        assertThat(created.getResponse().getStatus()).isEqualTo(201);
        assertThat(Api.json(created, "$.phoneHint")).endsWith(staffPhone.substring(5));
        String newId = Api.json(created, "$.id");

        clock.advance(Duration.ofMinutes(11));                                                         // the fresh-code window (10 min) has passed
        api.put("/api/v1/admin/users/" + newId + "/phone", cookie, "{\"phone\":\"" + newPhone() + "\"}").andExpect(status().isForbidden());
        assertThat(send(cookie).getResponse().getStatus()).isEqualTo(200);                              // step-up on an ACTIVE session: a new SMS
        assertThat(verify(cookie, code(ownerPhone)).getResponse().getStatus()).isEqualTo(200);

        String movedTo = newPhone();
        MvcResult moved = api.put("/api/v1/admin/users/" + newId + "/phone", cookie, "{\"phone\":\"" + movedTo + "\"}").andReturn();
        assertThat(moved.getResponse().getStatus()).isEqualTo(200);
        assertThat(Api.json(moved, "$.phoneHint")).endsWith(movedTo.substring(5));
        api.put("/api/v1/admin/users/" + newId + "/phone", cookie, "{\"phone\":\"12345\"}").andExpect(status().isBadRequest());
        assertThat(db.one("SELECT count(*) FROM audit_logs WHERE action='USER_PHONE_CHANGED' AND entity_id=?", Integer.class, newId)).isEqualTo(1);

        String noPhone = "{\"email\":\"nophone-" + UUID.randomUUID().toString().substring(0, 8) + "@test.example\",\"displayName\":\"X\",\"temporaryPassword\":\"Tmp-" + UUID.randomUUID() + "-aB9\",\"roles\":[\"ORDER_STAFF\"]}";
        MvcResult missing = api.post("/api/v1/admin/users", cookie, noPhone).andReturn();
        assertThat(missing.getResponse().getStatus()).isEqualTo(400);
        assertThat(Api.json(missing, "$.code")).isEqualTo("PHONE_REQUIRED");
    }
}
