package com.freshmart.migration;

import com.freshmart.support.IntegrationTest;
import com.freshmart.support.TestInfra;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** Structural guards over the real schema. These fail when a future migration forgets RLS, grants or uses floats. */
class MigrationIT extends IntegrationTest {
    @Autowired Flyway flyway;

    private List<String> column(String sql) throws Exception {
        try (Connection c = TestInfra.adminConnection(); Statement st = c.createStatement(); ResultSet rs = st.executeQuery(sql)) {
            List<String> out = new ArrayList<>();
            while (rs.next()) out.add(rs.getString(1));
            return out;
        }
    }

    @Test void allMigrationsAppliedAndChecksumsValid() {
        flyway.validate();
        assertThat(flyway.info().applied()).hasSize(12);
        assertThat(flyway.info().pending()).isEmpty();
    }

    @Test void runtimeAndMigratorRolesAreNotPrivileged() throws Exception {
        assertThat(column("SELECT rolname FROM pg_roles WHERE rolname IN ('freshmart_app','freshmart_migrator') " +
                "AND (rolsuper OR rolbypassrls OR rolcreaterole OR rolcreatedb OR rolreplication)")).isEmpty();
        assertThat(column("SELECT rolname FROM pg_roles WHERE rolname IN ('freshmart_app','freshmart_migrator')")).hasSize(2);
    }

    @Test void appRoleOwnsNothingAndCannotChangeSchema() throws Exception {
        assertThat(column("SELECT tablename FROM pg_tables WHERE schemaname='public' AND tableowner='freshmart_app'")).isEmpty();
        assertThat(column("SELECT has_schema_privilege('freshmart_app','public','CREATE')::text")).containsExactly("false");
        assertThat(column("SELECT has_table_privilege('freshmart_app','flyway_schema_history','SELECT')::text")).containsExactly("false");
    }

    @Test void everyTableWithStoreIdHasForcedRlsAndAPolicy() throws Exception {
        assertThat(column("""
            SELECT c.relname FROM pg_class c JOIN pg_namespace n ON n.oid=c.relnamespace
            JOIN information_schema.columns col ON col.table_schema='public' AND col.table_name=c.relname AND col.column_name='store_id'
            WHERE n.nspname='public' AND c.relkind='r'
              AND (NOT c.relrowsecurity OR NOT c.relforcerowsecurity
                   OR NOT EXISTS (SELECT 1 FROM pg_policy p WHERE p.polrelid=c.oid))
            """)).as("tables with store_id lacking FORCE RLS or a policy").isEmpty();
        assertThat(column("""
            SELECT count(*)::text FROM information_schema.columns
            WHERE table_schema='public' AND column_name='store_id'""").get(0)).isNotEqualTo("0");
    }

    @Test void appendOnlyTablesAreNotMutableByTheAppRole() throws Exception {
        for (String t : List.of("audit_logs", "security_events")) {
            assertThat(column("SELECT (has_table_privilege('freshmart_app','" + t + "','UPDATE') OR has_table_privilege('freshmart_app','" + t
                    + "','DELETE') OR has_table_privilege('freshmart_app','" + t + "','TRUNCATE'))::text")).containsExactly("false");
        }
        assertThat(column("SELECT has_table_privilege('freshmart_app','users','DELETE')::text")).containsExactly("false");
        for (String t : List.of("stores", "roles", "permissions", "role_permissions", "ledger_accounts")) {   // reference data is migration-managed
            assertThat(column("SELECT (has_table_privilege('freshmart_app','" + t + "','INSERT') OR has_table_privilege('freshmart_app','" + t
                    + "','UPDATE') OR has_table_privilege('freshmart_app','" + t + "','DELETE'))::text")).containsExactly("false");
        }
    }

    @Test void noFloatingPointColumns() throws Exception {
        assertThat(column("SELECT table_name||'.'||column_name FROM information_schema.columns WHERE table_schema='public' " +
                "AND data_type IN ('double precision','real')")).isEmpty();
    }

    @Test void seedDataAndExtensionsPresent() throws Exception {
        assertThat(column("SELECT code FROM roles ORDER BY code")).containsExactly("CUSTOMER_SUPPORT", "DELIVERY_STAFF", "FINANCE_STAFF",
                "INVENTORY_STAFF", "MANAGER", "ORDER_STAFF", "OWNER");
        assertThat(column("SELECT slug FROM stores")).contains("freshmart");   // seeded from the STORE_SLUG placeholder default
        assertThat(column("SELECT extname FROM pg_extension")).contains("vector", "pg_trgm", "pgcrypto");
        assertThat(column("SELECT '[1,2,3]'::vector(3)::text")).containsExactly("[1,2,3]");
    }

    @Test void paymentVerificationAndRefundPermissionsAreTightlyHeld() throws Exception {
        assertThat(column("SELECT r.code FROM role_permissions rp JOIN roles r ON r.id=rp.role_id WHERE rp.permission_code='PAYMENT_VERIFY' ORDER BY 1"))
                .containsExactly("FINANCE_STAFF", "OWNER");
        assertThat(column("SELECT r.code FROM role_permissions rp JOIN roles r ON r.id=rp.role_id WHERE rp.permission_code='REFUND_APPROVE'"))
                .containsExactly("OWNER");
        assertThat(column("SELECT code FROM roles WHERE mfa_required ORDER BY 1")).containsExactly("FINANCE_STAFF", "MANAGER", "OWNER");
        // No role that handles customers/orders/inventory/delivery may verify payments or see finance.
        assertThat(column("SELECT r.code FROM role_permissions rp JOIN roles r ON r.id=rp.role_id " +
                "WHERE rp.permission_code IN ('PAYMENT_VERIFY','FINANCE_VIEW','REFUND_APPROVE','REPORT_EXPORT') " +
                "AND r.code IN ('MANAGER','INVENTORY_STAFF','ORDER_STAFF','DELIVERY_STAFF','CUSTOMER_SUPPORT')")).isEmpty();
    }
}
