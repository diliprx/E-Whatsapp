package com.freshmart.identity;

import com.freshmart.support.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MvcResult;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** With mfa-for-all-staff on (the default for real deployments) even roles that never needed a second factor must enrol and use an authenticator app. */
@TestPropertySource(properties = "app.security.mfa-for-all-staff=true")
class MandatoryMfaIT extends IntegrationTest {
    @Autowired TestUsers users;
    @Autowired MutableClock clock;
    @Autowired com.freshmart.security.TotpService totp;
    Api api;

    @BeforeEach void init() { api = new Api(mvc, clock, totp); }

    @Test void aRoleThatNeverNeededMfaMustNowEnrolBeforeGettingIn() throws Exception {
        var a = users.create("DELIVERY_STAFF", false);
        MvcResult login = api.login(a.email(), a.password()).andExpect(status().isOk()).andReturn();
        assertThat(Api.json(login, "$.state")).isEqualTo("PENDING_MFA_ENROLL");
        String cookie = Api.cookieOf(login);
        api.get("/api/v1/auth/me", cookie).andExpect(status().isForbidden());                         // no access while enrolment is pending

        MvcResult start = api.post("/api/v1/auth/mfa/enroll/start", cookie, "").andExpect(status().isOk()).andReturn();
        String secret = Api.json(start, "$.secret");
        MvcResult done = api.post("/api/v1/auth/mfa/enroll/confirm", cookie, "{\"code\":\"" + api.currentCode(secret) + "\"}").andExpect(status().isOk()).andReturn();
        assertThat(Api.json(done, "$.state")).isEqualTo("ACTIVE");
        api.get("/api/v1/auth/me", Api.cookieOf(done)).andExpect(status().isOk());

        // every later login needs a code
        clock.advance(Duration.ofSeconds(35));
        MvcResult again = api.login(a.email(), a.password()).andExpect(status().isOk()).andReturn();
        assertThat(Api.json(again, "$.state")).isEqualTo("PENDING_MFA_VERIFY");
        MvcResult wrong = api.post("/api/v1/auth/mfa/verify", Api.cookieOf(again), "{\"code\":\"000000\"}").andReturn();
        assertThat(wrong.getResponse().getStatus()).isEqualTo(400);
        MvcResult ok = api.post("/api/v1/auth/mfa/verify", Api.cookieOf(again), "{\"code\":\"" + api.currentCode(secret) + "\"}").andReturn();
        assertThat(ok.getResponse().getStatus()).isEqualTo(200);
    }
}
