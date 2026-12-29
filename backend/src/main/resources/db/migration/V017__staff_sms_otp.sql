-- Phase 8c: staff sign-in second factor by SMS one-time code.
-- The phone number is personal data: stored encrypted. Codes are stored only as keyed hashes and are single-use.

ALTER TABLE users ADD COLUMN phone_enc text;

CREATE TABLE sms_otps (
    id          uuid PRIMARY KEY,
    store_id    uuid NOT NULL REFERENCES stores(id),
    user_id     uuid NOT NULL,
    code_hash   bytea NOT NULL,
    created_at  timestamptz NOT NULL,
    expires_at  timestamptz NOT NULL,
    attempts    int NOT NULL DEFAULT 0 CHECK (attempts >= 0),
    consumed_at timestamptz,
    FOREIGN KEY (user_id) REFERENCES users(id),
    CHECK (expires_at > created_at)
);
CREATE INDEX sms_otps_user_idx ON sms_otps (store_id, user_id, created_at DESC);
CREATE INDEX sms_otps_store_day_idx ON sms_otps (store_id, created_at);

ALTER TABLE sms_otps ENABLE ROW LEVEL SECURITY;
ALTER TABLE sms_otps FORCE ROW LEVEL SECURITY;
CREATE POLICY store_isolation ON sms_otps AS PERMISSIVE FOR ALL TO freshmart_app
    USING (store_id = app_store_id()) WITH CHECK (store_id = app_store_id());
GRANT SELECT, INSERT, UPDATE ON sms_otps TO freshmart_app;      -- never DELETE: send history is evidence for cost and abuse review

-- A code row may only move forward: attempts never decrease and a consumed code never comes back.
CREATE OR REPLACE FUNCTION sms_otps_guard() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.code_hash <> OLD.code_hash OR NEW.user_id <> OLD.user_id OR NEW.expires_at <> OLD.expires_at OR NEW.created_at <> OLD.created_at
       OR NEW.attempts < OLD.attempts OR (OLD.consumed_at IS NOT NULL AND NEW.consumed_at IS DISTINCT FROM OLD.consumed_at) THEN
        RAISE EXCEPTION 'sms_otps row % is immutable except forward progress', OLD.id USING ERRCODE = 'integrity_constraint_violation';
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER sms_otps_guard BEFORE UPDATE ON sms_otps FOR EACH ROW EXECUTE FUNCTION sms_otps_guard();
