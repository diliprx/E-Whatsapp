-- V001: helper functions shared by all later migrations.
-- Tenant context: the application sets `app.store_id` with set_config(..., is_local => true)
-- at the start of EVERY transaction. If it is unset/empty, app_store_id() is NULL and every
-- RLS policy evaluates to NULL => no rows visible or writable (fail closed).

CREATE FUNCTION app_store_id() RETURNS uuid
    LANGUAGE sql STABLE PARALLEL SAFE
AS $$ SELECT NULLIF(current_setting('app.store_id', true), '')::uuid $$;

CREATE FUNCTION prevent_mutation() RETURNS trigger
    LANGUAGE plpgsql
AS $$
BEGIN
    RAISE EXCEPTION 'table % is append-only: % is not permitted', TG_TABLE_NAME, TG_OP
        USING ERRCODE = 'integrity_constraint_violation';
END $$;

CREATE FUNCTION touch_updated_at() RETURNS trigger
    LANGUAGE plpgsql
AS $$
BEGIN
    NEW.updated_at := now();
    RETURN NEW;
END $$;
