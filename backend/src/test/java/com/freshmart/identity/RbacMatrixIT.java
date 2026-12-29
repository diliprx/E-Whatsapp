package com.freshmart.identity;

import com.freshmart.security.TotpService;
import com.freshmart.support.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.time.Duration;
import java.util.List;
import java.util.Map;

import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Role x endpoint matrix. Deny-by-default: anything not listed as allowed must be refused. */
class RbacMatrixIT extends IntegrationTest {
    @Autowired TestUsers users;
    @Autowired TotpService totp;
    Api api;

    @BeforeEach void init() { api = new Api(mvc, clock, totp); }

    private static final List<String> ROLES = List.of("OWNER", "MANAGER", "INVENTORY_STAFF", "ORDER_STAFF", "DELIVERY_STAFF", "FINANCE_STAFF", "CUSTOMER_SUPPORT");
    private static final Map<String, List<String>> ALLOWED = Map.of(
            "/api/v1/admin/users",         List.of("OWNER", "MANAGER"),          // USER_VIEW / USER_MANAGE
            "/api/v1/admin/audit-logs",    List.of("OWNER"),                      // AUDIT_VIEW
            "/api/v1/admin/security-events", List.of("OWNER"),                    // SECURITY_EVENT_VIEW
            "/actuator/metrics",           List.of("OWNER"),                      // ACTUATOR_VIEW
            "/api/v1/admin/_probe/payment-verify", List.of("OWNER", "FINANCE_STAFF")); // PAYMENT_VERIFY + fresh MFA

    @Test void matrixIsEnforcedForEveryRole() throws Exception {
        for (String role : ROLES) {
            boolean mfa = role.equals("OWNER") || role.equals("FINANCE_STAFF") || role.equals("MANAGER");
            var account = users.create(role, mfa);
            String cookie = api.fullLogin(account);
            for (var e : ALLOWED.entrySet()) {
                var result = api.get(e.getKey(), cookie);
                if (e.getValue().contains(role)) result.andExpect(status().isOk());
                else result.andExpect(status().isForbidden());
            }
        }
    }

    @Test void anonymousCallsAreUnauthorizedEverywhere() throws Exception {
        for (String path : ALLOWED.keySet()) api.get(path, null).andExpect(status().isUnauthorized());
        api.get("/api/v1/does-not-exist", null).andExpect(status().isUnauthorized());      // deny-by-default
        api.get("/api/v1/auth/me", null).andExpect(status().isUnauthorized());
    }

    @Test void paymentVerificationNeedsFreshMfaStepUp() throws Exception {
        var finance = users.create("FINANCE_STAFF", true);
        String cookie = api.fullLogin(finance);
        api.get("/api/v1/admin/_probe/payment-verify", cookie).andExpect(status().isOk());
        clock.advance(Duration.ofMinutes(11));                                              // MFA freshness window (10 min) lapsed
        api.get("/api/v1/auth/me", cookie).andExpect(status().isOk());                      // session itself still valid
        api.get("/api/v1/admin/_probe/payment-verify", cookie).andExpect(status().isForbidden());
        api.post("/api/v1/auth/mfa/verify", cookie, "{\"code\":\"" + api.currentCode(finance.mfaSecret()) + "\"}").andExpect(status().isOk());
        api.get("/api/v1/admin/_probe/payment-verify", cookie).andExpect(status().isOk());
    }

    @Test void deniedAccessIsRecordedAsSecurityEvent() throws Exception {
        var staff = users.create("ORDER_STAFF", false);
        String cookie = api.fullLogin(staff);
        api.get("/api/v1/admin/audit-logs", cookie).andExpect(status().isForbidden());
        var owner = users.create("OWNER", true);
        String oc = api.fullLogin(owner);
        var res = api.get("/api/v1/admin/security-events?limit=100", oc).andReturn().getResponse();
        String body = res.getContentAsString();
        org.assertj.core.api.Assertions.assertThat(body).contains("ACCESS_DENIED").contains(staff.id().toString());
    }

    @Test void mutationEndpointsRefuseNonOwners() throws Exception {
        var mgr = users.create("MANAGER", true);
        String c = api.fullLogin(mgr);
        api.post("/api/v1/admin/users", c, "{\"email\":\"x@y.example\",\"displayName\":\"X\",\"temporaryPassword\":\"A-long-temporary-pass-1\",\"roles\":[\"OWNER\"]}")
                .andExpect(status().isForbidden());                                         // MANAGER cannot mint an OWNER
    }
}
