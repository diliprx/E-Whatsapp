package com.freshmart.identity;

import com.freshmart.security.TotpService;
import com.freshmart.support.Api;
import com.freshmart.support.IntegrationTest;
import com.freshmart.support.TestInfra;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;

import static org.assertj.core.api.Assertions.assertThat;

/** Runs against its own store (own Spring context) so "store has no users yet" is deterministic. */
@TestPropertySource(properties = {
        "app.store.slug=bootstrap-test",
        "app.bootstrap.owner-email=First.Owner@Shop.Example"})
class BootstrapOwnerIT extends IntegrationTest {
    static {
        try {
            TestInfra.ensureStarted();
            org.flywaydb.core.Flyway.configure()
                    .dataSource(TestInfra.POSTGRES.getJdbcUrl(), "freshmart_migrator", TestInfra.MIGRATOR_PW)
                    .placeholders(java.util.Map.of("default_store_slug", "freshmart", "default_store_name", "FreshMart"))
                    .load().migrate();       // idempotent: the application's own Flyway run is then a no-op
            try (Connection c = TestInfra.adminConnection(); PreparedStatement p = c.prepareStatement(
                    "INSERT INTO stores(slug, display_name) VALUES ('bootstrap-test', 'Bootstrap Test') ON CONFLICT DO NOTHING")) { p.execute(); }
        } catch (Exception e) { throw new ExceptionInInitializerError(e); }
    }
    private static final String INITIAL_PW = "Pw-" + java.util.UUID.randomUUID() + "-xQ7";   // random per run: no literal secrets in git
    private static final String NEW_PW = "Pw-" + java.util.UUID.randomUUID() + "-zK3";

    @org.springframework.test.context.DynamicPropertySource
    static void bootstrapPassword(org.springframework.test.context.DynamicPropertyRegistry r) { r.add("app.bootstrap.owner-password", () -> INITIAL_PW); }

    @Autowired TotpService totp;

    private static String one(String sql) throws Exception {
        try (Connection c = TestInfra.adminConnection(); Statement st = c.createStatement(); ResultSet rs = st.executeQuery(sql)) { rs.next(); return rs.getString(1); }
    }

    @Test void createsExactlyOneOwnerWhoMustChangePasswordAndEnrolMfa() throws Exception {
        String store = "(SELECT id FROM stores WHERE slug='bootstrap-test')";
        assertThat(one("SELECT count(*) FROM users WHERE store_id=" + store)).isEqualTo("1");
        assertThat(one("SELECT string_agg(r.code, ',') FROM user_roles ur JOIN roles r ON r.id=ur.role_id WHERE ur.store_id=" + store)).isEqualTo("OWNER");
        assertThat(one("SELECT email||'|'||must_change_password FROM users WHERE store_id=" + store)).isEqualTo("first.owner@shop.example|true");
        assertThat(one("SELECT count(*) FROM audit_logs WHERE action='OWNER_BOOTSTRAPPED' AND store_id=" + store)).isEqualTo("1");
        assertThat(one("SELECT count(*) FROM audit_logs WHERE details::text LIKE '%" + INITIAL_PW + "%'")).isEqualTo("0");

        Api api = new Api(mvc, clock, totp);
        var login = api.login("first.owner@shop.example", INITIAL_PW).andReturn();
        assertThat(Api.json(login, "$.state")).isEqualTo("PENDING_PASSWORD_CHANGE");
        var changed = api.post("/api/v1/auth/password", Api.cookieOf(login),
                "{\"currentPassword\":\"" + INITIAL_PW + "\",\"newPassword\":\"" + NEW_PW + "\"}").andReturn();
        assertThat(Api.json(changed, "$.state")).isEqualTo("PENDING_MFA_ENROLL");           // OWNER can never skip MFA
    }
}
