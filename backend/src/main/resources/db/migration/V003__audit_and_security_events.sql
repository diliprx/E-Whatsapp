-- V003: tamper-evident audit log (hash chain computed IN the database) and security events.

CREATE TABLE audit_logs (
    id            uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    store_id      uuid NOT NULL REFERENCES stores(id),
    seq           bigint NOT NULL,
    occurred_at   timestamptz NOT NULL DEFAULT clock_timestamp(),
    actor_user_id uuid,
    actor_label   text,
    action        text NOT NULL CHECK (action ~ '^[A-Z0-9_]{3,80}$'),
    entity_type   text,
    entity_id     text,
    details       jsonb NOT NULL DEFAULT '{}'::jsonb,
    request_id    text,
    prev_hash     bytea,
    row_hash      bytea NOT NULL,
    UNIQUE (store_id, seq)
);

CREATE FUNCTION audit_row_digest(a audit_logs) RETURNS bytea
    LANGUAGE sql IMMUTABLE
    SET search_path = public, pg_temp
AS $$
    SELECT digest(concat_ws('|', a.store_id::text, a.seq::text,
                            to_char(a.occurred_at AT TIME ZONE 'UTC', 'YYYY-MM-DD"T"HH24:MI:SS.US'),
                            coalesce(a.actor_user_id::text, ''), coalesce(a.actor_label, ''),
                            a.action, coalesce(a.entity_type, ''), coalesce(a.entity_id, ''),
                            a.details::text, coalesce(a.request_id, ''),
                            coalesce(encode(a.prev_hash, 'hex'), '')), 'sha256')
$$;

-- The application cannot choose seq / hashes / timestamp: the trigger overwrites them.
CREATE FUNCTION audit_chain_before_insert() RETURNS trigger
    LANGUAGE plpgsql
    SET search_path = public, pg_temp
AS $$
DECLARE last_seq bigint; last_hash bytea;
BEGIN
    PERFORM pg_advisory_xact_lock(hashtextextended('audit:' || NEW.store_id::text, 0));
    SELECT seq, row_hash INTO last_seq, last_hash
      FROM audit_logs WHERE store_id = NEW.store_id ORDER BY seq DESC LIMIT 1;
    NEW.seq         := coalesce(last_seq, 0) + 1;
    NEW.prev_hash   := last_hash;
    NEW.occurred_at := clock_timestamp();
    NEW.row_hash    := audit_row_digest(NEW);
    RETURN NEW;
END $$;

CREATE TRIGGER audit_chain BEFORE INSERT ON audit_logs FOR EACH ROW EXECUTE FUNCTION audit_chain_before_insert();
CREATE TRIGGER audit_no_mutation BEFORE UPDATE OR DELETE ON audit_logs FOR EACH ROW EXECUTE FUNCTION prevent_mutation();
CREATE TRIGGER audit_no_truncate BEFORE TRUNCATE ON audit_logs FOR EACH STATEMENT EXECUTE FUNCTION prevent_mutation();

-- Returns the first sequence number whose link or hash is broken, or NULL if the chain is intact.
CREATE FUNCTION verify_audit_chain(p_store uuid) RETURNS bigint
    LANGUAGE plpgsql STABLE
    SET search_path = public, pg_temp
AS $$
DECLARE r audit_logs; expected_prev bytea := NULL; expected_seq bigint := 1;
BEGIN
    FOR r IN SELECT * FROM audit_logs WHERE store_id = p_store ORDER BY seq LOOP
        IF r.seq <> expected_seq OR r.prev_hash IS DISTINCT FROM expected_prev
           OR r.row_hash <> audit_row_digest(r) THEN
            RETURN r.seq;
        END IF;
        expected_prev := r.row_hash;
        expected_seq := expected_seq + 1;
    END LOOP;
    RETURN NULL;
END $$;

CREATE TABLE security_events (
    id            uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    store_id      uuid NOT NULL REFERENCES stores(id),
    occurred_at   timestamptz NOT NULL DEFAULT now(),
    event_type    text NOT NULL CHECK (event_type ~ '^[A-Z0-9_]{3,80}$'),
    severity      text NOT NULL CHECK (severity IN ('INFO','WARNING','HIGH','CRITICAL')),
    actor_user_id uuid,
    ip            text,
    details       jsonb NOT NULL DEFAULT '{}'::jsonb,
    request_id    text
);
CREATE INDEX security_events_time ON security_events(store_id, occurred_at DESC);
CREATE TRIGGER security_events_no_mutation BEFORE UPDATE OR DELETE ON security_events FOR EACH ROW EXECUTE FUNCTION prevent_mutation();
CREATE TRIGGER security_events_no_truncate BEFORE TRUNCATE ON security_events FOR EACH STATEMENT EXECUTE FUNCTION prevent_mutation();
