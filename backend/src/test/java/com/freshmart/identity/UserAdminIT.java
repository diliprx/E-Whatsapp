package com.freshmart.identity;

import com.freshmart.security.TotpService;
import com.freshmart.support.*;
import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class UserAdminIT extends IntegrationTest {
    @Autowired TestUsers users;
    @Autowired TotpService totp;
    Api api;

    @BeforeEach void init() { api = new Api(mvc, clock, totp); }

    private static long count(String sql) throws Exception {
        try (Connection c = TestInfra.adminConnection(); Statement st = c.createStatement(); ResultSet rs = st.executeQuery(sql)) { rs.next(); return rs.getLong(1); }
    }

    @Test void ownerCreatesStaffWhoMustChangePasswordAndTheActionIsAudited() throws Exception {
        var owner = users.create("OWNER", true);
        String oc = api.fullLogin(owner);
        String email = "new-" + UUID.randomUUID().toString().substring(0, 6) + "@test.example";
        String body = api.post("/api/v1/admin/users", oc, "{\"email\":\"" + email + "\",\"displayName\":\"New Staff\",\"temporaryPassword\":\"Temp-Passphrase-Long-77\",\"roles\":[\"ORDER_STAFF\"]}")
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        assertThat(body).doesNotContain("Temp-Passphrase").doesNotContain("password");
        assertThat(JsonPath.<String>read(body, "$.roles[0]")).isEqualTo("ORDER_STAFF");
        assertThat(json(api.login(email, "Temp-Passphrase-Long-77").andReturn())).isEqualTo("PENDING_PASSWORD_CHANGE");
        assertThat(count("SELECT count(*) FROM audit_logs WHERE action='USER_CREATED' AND actor_user_id='" + owner.id() + "'")).isPositive();
        assertThat(count("SELECT count(*) FROM audit_logs WHERE details::text LIKE '%Temp-Passphrase%'")).isZero();
    }

    private static String json(org.springframework.test.web.servlet.MvcResult r) throws Exception { return Api.json(r, "$.state"); }

    @Test void weakTemporaryPasswordsAndUnknownRolesAreRejected() throws Exception {
        String oc = api.fullLogin(users.create("OWNER", true));
        api.post("/api/v1/admin/users", oc, "{\"email\":\"w@test.example\",\"displayName\":\"W\",\"temporaryPassword\":\"password1234\",\"roles\":[\"ORDER_STAFF\"]}").andExpect(status().isBadRequest());
        api.post("/api/v1/admin/users", oc, "{\"email\":\"w2@test.example\",\"displayName\":\"W\",\"temporaryPassword\":\"Temp-Passphrase-Long-77\",\"roles\":[\"GOD_MODE\"]}").andExpect(status().isBadRequest());
        api.post("/api/v1/admin/users", oc, "{\"email\":\"w3@test.example\",\"displayName\":\"W\",\"temporaryPassword\":\"Temp-Passphrase-Long-77\",\"roles\":[],\"isAdmin\":true}").andExpect(status().isBadRequest());
    }

    @Test void cannotReachAnotherStoresUserById() throws Exception {
        UUID otherStore = UUID.randomUUID(), otherUser = UUID.randomUUID();
        try (Connection c = TestInfra.adminConnection()) {
            try (PreparedStatement p = c.prepareStatement("INSERT INTO stores(id, slug, display_name) VALUES (?,?,'Other')")) { p.setObject(1, otherStore); p.setString(2, "other-" + otherStore.toString().substring(0, 8)); p.execute(); }
            try (PreparedStatement p = c.prepareStatement("INSERT INTO users(id, store_id, email, display_name, password_hash) VALUES (?,?, 'o@o.example','O','x')")) { p.setObject(1, otherUser); p.setObject(2, otherStore); p.execute(); }
        }
        String oc = api.fullLogin(users.create("OWNER", true));
        api.put("/api/v1/admin/users/" + otherUser + "/roles", oc, "{\"roles\":[\"OWNER\"]}").andExpect(status().isNotFound());
        api.post("/api/v1/admin/users/" + otherUser + "/disable", oc, null).andExpect(status().isNotFound());
        api.post("/api/v1/admin/users/" + otherUser + "/reset-mfa", oc, null).andExpect(status().isNotFound());
        assertThat(api.get("/api/v1/admin/users?size=100", oc).andReturn().getResponse().getContentAsString()).doesNotContain("o@o.example");
    }

    @Test void ownerCannotLockOutTheStoreOrEscalateThemselves() throws Exception {
        var owner = users.create("OWNER", true);
        String oc = api.fullLogin(owner);
        api.put("/api/v1/admin/users/" + owner.id() + "/roles", oc, "{\"roles\":[\"MANAGER\"]}").andExpect(status().isForbidden());
        api.post("/api/v1/admin/users/" + owner.id() + "/disable", oc, null).andExpect(status().isForbidden());
    }

    @Test void changingRolesOrDisablingKillsTheTargetsSessions() throws Exception {
        String oc = api.fullLogin(users.create("OWNER", true));
        var staff = users.create("ORDER_STAFF", false);
        String sc = api.fullLogin(staff);
        api.get("/api/v1/auth/me", sc).andExpect(status().isOk());
        api.put("/api/v1/admin/users/" + staff.id() + "/roles", oc, "{\"roles\":[\"DELIVERY_STAFF\"]}").andExpect(status().isOk());
        api.get("/api/v1/auth/me", sc).andExpect(status().isUnauthorized());
        String sc2 = api.fullLogin(staff);
        api.post("/api/v1/admin/users/" + staff.id() + "/disable", oc, null).andExpect(status().isOk());
        api.get("/api/v1/auth/me", sc2).andExpect(status().isUnauthorized());
        api.login(staff.email(), staff.password()).andExpect(status().isUnauthorized());
    }

    @Test void mfaResetForcesReEnrolment() throws Exception {
        String oc = api.fullLogin(users.create("OWNER", true));
        var fin = users.create("FINANCE_STAFF", true);
        api.post("/api/v1/admin/users/" + fin.id() + "/reset-mfa", oc, null).andExpect(status().isNoContent());
        assertThat(json(api.login(fin.email(), fin.password()).andReturn())).isEqualTo("PENDING_MFA_ENROLL");
        assertThat(count("SELECT count(*) FROM security_events WHERE event_type='MFA_RESET'")).isPositive();
    }

    @Test void mutationNeedsFreshMfa() throws Exception {
        var owner = users.create("OWNER", true);
        String oc = api.fullLogin(owner);
        clock.advance(java.time.Duration.ofMinutes(11));
        api.post("/api/v1/admin/users/" + UUID.randomUUID() + "/disable", oc, null).andExpect(status().isForbidden());
    }

    @Test void paginationIsCapped() throws Exception {
        String oc = api.fullLogin(users.create("OWNER", true));
        String body = api.get("/api/v1/admin/users?size=100000", oc).andReturn().getResponse().getContentAsString();
        assertThat(JsonPath.<java.util.List<?>>read(body, "$").size()).isLessThanOrEqualTo(100);
        api.get("/api/v1/admin/audit-logs?limit=100000", oc).andExpect(status().isOk());
    }
}
