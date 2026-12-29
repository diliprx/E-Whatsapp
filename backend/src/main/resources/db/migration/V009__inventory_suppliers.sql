-- V009: inventory (on-hand / reserved), immutable movement ledger, expiring reservations, suppliers.
-- Quantities are in canonical BASE units: grams, millilitres, pieces. NUMERIC(14,3), never floating point.

CREATE TABLE suppliers (
    id           uuid PRIMARY KEY,
    store_id     uuid NOT NULL REFERENCES stores(id),
    name         text NOT NULL CHECK (length(name) BETWEEN 1 AND 150),
    contact_name text CHECK (length(contact_name) <= 120),
    phone_enc    text,                         -- AES-GCM envelope (FieldCipher), never plaintext
    notes        text CHECK (length(notes) <= 1000),
    active       boolean NOT NULL DEFAULT true,
    version      bigint NOT NULL DEFAULT 0,
    created_at   timestamptz NOT NULL DEFAULT now(),
    updated_at   timestamptz NOT NULL DEFAULT now(),
    UNIQUE (store_id, id)
);
CREATE UNIQUE INDEX suppliers_name_unique ON suppliers(store_id, lower(name));
CREATE TRIGGER suppliers_touch BEFORE UPDATE ON suppliers FOR EACH ROW EXECUTE FUNCTION touch_updated_at();

CREATE TABLE inventory (
    product_id        uuid PRIMARY KEY,
    store_id          uuid NOT NULL,
    on_hand_qty       numeric(14,3) NOT NULL DEFAULT 0 CHECK (on_hand_qty >= 0),
    reserved_qty      numeric(14,3) NOT NULL DEFAULT 0 CHECK (reserved_qty >= 0),
    reorder_threshold numeric(14,3) NOT NULL DEFAULT 0 CHECK (reorder_threshold >= 0),
    version           bigint NOT NULL DEFAULT 0,
    updated_at        timestamptz NOT NULL DEFAULT now(),
    -- The database itself refuses negative stock and over-reservation, whatever the application does.
    CHECK (reserved_qty <= on_hand_qty),
    FOREIGN KEY (store_id, product_id) REFERENCES products(store_id, id)
);
CREATE TRIGGER inventory_touch BEFORE UPDATE ON inventory FOR EACH ROW EXECUTE FUNCTION touch_updated_at();

CREATE TABLE inventory_movements (
    id              uuid PRIMARY KEY,
    store_id        uuid NOT NULL,
    product_id      uuid NOT NULL,
    movement_type   text NOT NULL CHECK (movement_type IN ('OPENING','RECEIPT','ADJUSTMENT','SPOILAGE','RETURN','RESERVE','RELEASE','SALE')),
    qty_delta       numeric(14,3) NOT NULL,      -- change to on_hand
    reserved_delta  numeric(14,3) NOT NULL DEFAULT 0,
    on_hand_after   numeric(14,3) NOT NULL,
    reserved_after  numeric(14,3) NOT NULL,
    reference_type  text,
    reference_id    text,
    reason          text CHECK (length(reason) <= 300),
    actor_user_id   uuid,
    idempotency_key text CHECK (length(idempotency_key) BETWEEN 8 AND 100),
    created_at      timestamptz NOT NULL DEFAULT now(),
    UNIQUE (store_id, idempotency_key),
    FOREIGN KEY (store_id, product_id) REFERENCES products(store_id, id)
);
CREATE INDEX inventory_movements_product ON inventory_movements(store_id, product_id, created_at DESC);
CREATE TRIGGER movements_no_mutation BEFORE UPDATE OR DELETE ON inventory_movements FOR EACH ROW EXECUTE FUNCTION prevent_mutation();
CREATE TRIGGER movements_no_truncate BEFORE TRUNCATE ON inventory_movements FOR EACH STATEMENT EXECUTE FUNCTION prevent_mutation();

CREATE TABLE stock_reservations (
    id              uuid PRIMARY KEY,
    store_id        uuid NOT NULL,
    product_id      uuid NOT NULL,
    quantity        numeric(14,3) NOT NULL CHECK (quantity > 0),
    status          text NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE','COMMITTED','RELEASED','EXPIRED')),
    owner_ref       text NOT NULL CHECK (length(owner_ref) BETWEEN 1 AND 100),
    idempotency_key text CHECK (length(idempotency_key) BETWEEN 8 AND 100),
    expires_at      timestamptz NOT NULL,
    created_at      timestamptz NOT NULL DEFAULT now(),
    resolved_at     timestamptz,
    resolution_ref  text,
    UNIQUE (store_id, idempotency_key),
    FOREIGN KEY (store_id, product_id) REFERENCES products(store_id, id)
);
CREATE INDEX stock_reservations_due ON stock_reservations(expires_at) WHERE status = 'ACTIVE';
CREATE INDEX stock_reservations_owner ON stock_reservations(store_id, owner_ref);

-- A reservation resolves exactly once: ACTIVE -> COMMITTED | RELEASED | EXPIRED. Nothing else may change.
CREATE FUNCTION reservation_guard() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF OLD.status <> 'ACTIVE' OR NEW.status = 'ACTIVE' THEN
        RAISE EXCEPTION 'reservation % already resolved or invalid transition', OLD.id USING ERRCODE = 'integrity_constraint_violation';
    END IF;
    IF NEW.id <> OLD.id OR NEW.store_id <> OLD.store_id OR NEW.product_id <> OLD.product_id
       OR NEW.quantity <> OLD.quantity OR NEW.owner_ref <> OLD.owner_ref OR NEW.expires_at <> OLD.expires_at THEN
        RAISE EXCEPTION 'reservation % immutable fields changed', OLD.id USING ERRCODE = 'integrity_constraint_violation';
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER reservations_guard BEFORE UPDATE ON stock_reservations FOR EACH ROW EXECUTE FUNCTION reservation_guard();
CREATE TRIGGER reservations_no_delete BEFORE DELETE ON stock_reservations FOR EACH ROW EXECUTE FUNCTION prevent_mutation();

DO $$
DECLARE t text;
BEGIN
    FOREACH t IN ARRAY ARRAY['suppliers','inventory','inventory_movements','stock_reservations']
    LOOP
        EXECUTE format('ALTER TABLE %I ENABLE ROW LEVEL SECURITY', t);
        EXECUTE format('ALTER TABLE %I FORCE ROW LEVEL SECURITY', t);
        EXECUTE format('CREATE POLICY store_isolation ON %I AS PERMISSIVE FOR ALL TO freshmart_app '
                       'USING (store_id = app_store_id()) WITH CHECK (store_id = app_store_id())', t);
    END LOOP;
END $$;

GRANT SELECT, INSERT, UPDATE ON suppliers, inventory, stock_reservations TO freshmart_app;
GRANT SELECT, INSERT         ON inventory_movements TO freshmart_app;               -- append-only ledger
