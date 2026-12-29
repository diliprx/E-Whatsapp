-- V004: Row-Level Security on every store-scoped table + explicit least-privilege grants.
-- FORCE ROW LEVEL SECURITY makes the policies apply even to the table owner (migrator);
-- the policy is granted only TO freshmart_app, so any other role sees nothing.
-- freshmart_app is NOSUPERUSER / NOBYPASSRLS / not an owner (created in infrastructure init script).

DO $$
DECLARE t text;
BEGIN
    FOREACH t IN ARRAY ARRAY['users','user_roles','user_mfa','user_recovery_codes','admin_sessions',
                             'login_attempts','audit_logs','security_events']
    LOOP
        EXECUTE format('ALTER TABLE %I ENABLE ROW LEVEL SECURITY', t);
        EXECUTE format('ALTER TABLE %I FORCE ROW LEVEL SECURITY', t);
        EXECUTE format('CREATE POLICY store_isolation ON %I AS PERMISSIVE FOR ALL TO freshmart_app '
                       'USING (store_id = app_store_id()) WITH CHECK (store_id = app_store_id())', t);
    END LOOP;
END $$;

-- Explicit grants (no default privileges, no ALL).
GRANT SELECT                         ON stores, roles, permissions, role_permissions TO freshmart_app;
GRANT SELECT, INSERT, UPDATE         ON users TO freshmart_app;                 -- accounts are disabled, never deleted
GRANT SELECT, INSERT, DELETE         ON user_roles TO freshmart_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON user_mfa, user_recovery_codes, admin_sessions TO freshmart_app;
GRANT SELECT, INSERT, DELETE         ON login_attempts TO freshmart_app;        -- DELETE only for retention purge
GRANT SELECT, INSERT                 ON audit_logs, security_events TO freshmart_app; -- append-only
GRANT EXECUTE ON FUNCTION app_store_id(), verify_audit_chain(uuid) TO freshmart_app;
