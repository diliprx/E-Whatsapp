-- V015: discounts on orders, coupons, loyalty points.
-- Money model: orders.subtotal stays the amount the customer actually pays for goods (AFTER discount), so total = subtotal + delivery_fee,
-- the ledger posting (sales net of GST) and COGS keep working unchanged. list_subtotal (before discount) is derived: subtotal + discount_total.

ALTER TABLE orders ADD COLUMN discount_total numeric(14,2) NOT NULL DEFAULT 0 CHECK (discount_total >= 0);
ALTER TABLE orders ADD COLUMN list_subtotal numeric(14,2) GENERATED ALWAYS AS (subtotal + discount_total) STORED;
ALTER TABLE order_items ADD COLUMN line_discount numeric(14,2) NOT NULL DEFAULT 0 CHECK (line_discount >= 0);   -- line_total is already net of this

CREATE OR REPLACE FUNCTION orders_guard() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.id <> OLD.id OR NEW.store_id <> OLD.store_id OR NEW.order_no <> OLD.order_no OR NEW.customer_id <> OLD.customer_id
       OR NEW.subtotal <> OLD.subtotal OR NEW.tax_included <> OLD.tax_included OR NEW.delivery_fee <> OLD.delivery_fee OR NEW.total <> OLD.total
       OR NEW.discount_total <> OLD.discount_total
       OR NEW.fulfilment_type <> OLD.fulfilment_type OR NEW.idempotency_key <> OLD.idempotency_key
       OR NEW.address_enc IS DISTINCT FROM OLD.address_enc THEN
        RAISE EXCEPTION 'order % financial or identity fields are immutable', OLD.id USING ERRCODE = 'integrity_constraint_violation';
    END IF;
    IF OLD.status IN ('DELIVERED','COMPLETED','CANCELLED','EXPIRED') AND NEW.status <> OLD.status THEN
        RAISE EXCEPTION 'order % is in a terminal state', OLD.id USING ERRCODE = 'integrity_constraint_violation';
    END IF;
    NEW.updated_at := now();
    RETURN NEW;
END $$;

-- ------------------------------------------------------------------ coupons
CREATE TABLE coupons (
    id                 uuid PRIMARY KEY,
    store_id           uuid NOT NULL REFERENCES stores(id),
    code               text NOT NULL CHECK (code ~ '^[A-Z0-9]{4,20}$'),
    description        text CHECK (length(description) <= 200),
    kind               text NOT NULL CHECK (kind IN ('PERCENT','FLAT')),
    value              numeric(14,2) NOT NULL CHECK (value > 0),
    min_order          numeric(14,2) NOT NULL DEFAULT 0 CHECK (min_order >= 0),
    max_discount       numeric(14,2) CHECK (max_discount > 0),
    valid_from         timestamptz NOT NULL,
    valid_to           timestamptz NOT NULL,
    total_limit        int CHECK (total_limit > 0),
    per_customer_limit int NOT NULL DEFAULT 1 CHECK (per_customer_limit > 0),
    first_order_only   boolean NOT NULL DEFAULT false,
    active             boolean NOT NULL DEFAULT true,
    created_by         uuid,
    created_at         timestamptz NOT NULL DEFAULT now(),
    updated_at         timestamptz NOT NULL DEFAULT now(),
    UNIQUE (store_id, code),
    UNIQUE (store_id, id),
    CHECK (valid_to > valid_from),
    CHECK (kind <> 'PERCENT' OR value <= 90)
);

-- The terms of a coupon never change after creation (customers were promised them); only switching it off, shortening/extending its end date and its total cap may change.
CREATE FUNCTION coupons_guard() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.id <> OLD.id OR NEW.store_id <> OLD.store_id OR NEW.code <> OLD.code OR NEW.kind <> OLD.kind OR NEW.value <> OLD.value OR NEW.min_order <> OLD.min_order
       OR NEW.max_discount IS DISTINCT FROM OLD.max_discount OR NEW.valid_from <> OLD.valid_from OR NEW.per_customer_limit <> OLD.per_customer_limit
       OR NEW.first_order_only <> OLD.first_order_only THEN
        RAISE EXCEPTION 'coupon % terms are immutable', OLD.id USING ERRCODE = 'integrity_constraint_violation';
    END IF;
    NEW.updated_at := now();
    RETURN NEW;
END $$;
CREATE TRIGGER coupons_guard_trg BEFORE UPDATE ON coupons FOR EACH ROW EXECUTE FUNCTION coupons_guard();
CREATE TRIGGER coupons_no_delete BEFORE DELETE ON coupons FOR EACH ROW EXECUTE FUNCTION prevent_mutation();

CREATE TABLE coupon_redemptions (
    id          uuid PRIMARY KEY,
    store_id    uuid NOT NULL,
    coupon_id   uuid NOT NULL,
    customer_id uuid NOT NULL,
    order_id    uuid NOT NULL,
    amount      numeric(14,2) NOT NULL CHECK (amount > 0),
    status      text NOT NULL CHECK (status IN ('RESERVED','CONFIRMED','RELEASED')),
    created_at  timestamptz NOT NULL DEFAULT now(),
    updated_at  timestamptz NOT NULL DEFAULT now(),
    UNIQUE (store_id, order_id),
    FOREIGN KEY (store_id, coupon_id) REFERENCES coupons(store_id, id),
    FOREIGN KEY (store_id, order_id) REFERENCES orders(store_id, id),
    FOREIGN KEY (store_id, customer_id) REFERENCES customers(store_id, id)
);
CREATE INDEX coupon_redemptions_coupon ON coupon_redemptions(store_id, coupon_id, status);
CREATE INDEX coupon_redemptions_customer ON coupon_redemptions(store_id, coupon_id, customer_id, status);

CREATE FUNCTION coupon_redemptions_guard() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.id <> OLD.id OR NEW.coupon_id <> OLD.coupon_id OR NEW.customer_id <> OLD.customer_id OR NEW.order_id <> OLD.order_id OR NEW.amount <> OLD.amount THEN
        RAISE EXCEPTION 'redemption % is immutable except for its status', OLD.id USING ERRCODE = 'integrity_constraint_violation';
    END IF;
    IF NEW.status <> OLD.status AND NOT ((OLD.status = 'RESERVED' AND NEW.status IN ('CONFIRMED','RELEASED')) OR (OLD.status = 'CONFIRMED' AND NEW.status = 'RELEASED')) THEN
        RAISE EXCEPTION 'redemption % cannot go from % to %', OLD.id, OLD.status, NEW.status USING ERRCODE = 'integrity_constraint_violation';
    END IF;
    NEW.updated_at := now();
    RETURN NEW;
END $$;
CREATE TRIGGER coupon_redemptions_guard_trg BEFORE UPDATE ON coupon_redemptions FOR EACH ROW EXECUTE FUNCTION coupon_redemptions_guard();
CREATE TRIGGER coupon_redemptions_no_delete BEFORE DELETE ON coupon_redemptions FOR EACH ROW EXECUTE FUNCTION prevent_mutation();

-- ------------------------------------------------------------------ loyalty
CREATE TABLE loyalty_accounts (
    store_id        uuid NOT NULL,
    customer_id     uuid NOT NULL,
    balance         int NOT NULL DEFAULT 0 CHECK (balance >= 0),      -- the database itself refuses an overdraft
    lifetime_earned int NOT NULL DEFAULT 0 CHECK (lifetime_earned >= 0),
    updated_at      timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (store_id, customer_id),
    FOREIGN KEY (store_id, customer_id) REFERENCES customers(store_id, id)
);

CREATE TABLE loyalty_ledger (
    id            uuid PRIMARY KEY,
    store_id      uuid NOT NULL,
    customer_id   uuid NOT NULL,
    entry_type    text NOT NULL CHECK (entry_type IN ('EARN','REDEEM','RESTORE','REVERSE','ADJUST')),
    points        int NOT NULL CHECK (points <> 0),
    balance_after int NOT NULL CHECK (balance_after >= 0),
    order_id      uuid,
    reason        text CHECK (length(reason) <= 200),
    created_by    uuid,
    created_at    timestamptz NOT NULL DEFAULT now(),
    FOREIGN KEY (store_id, customer_id) REFERENCES customers(store_id, id),
    CHECK ((entry_type IN ('EARN','RESTORE') AND points > 0) OR (entry_type IN ('REDEEM','REVERSE') AND points < 0) OR entry_type = 'ADJUST'),
    CHECK (entry_type <> 'ADJUST' OR (reason IS NOT NULL AND created_by IS NOT NULL))
);
CREATE UNIQUE INDEX loyalty_ledger_once_per_order ON loyalty_ledger(store_id, order_id, entry_type) WHERE order_id IS NOT NULL;
CREATE INDEX loyalty_ledger_customer ON loyalty_ledger(store_id, customer_id, created_at DESC);
CREATE TRIGGER loyalty_ledger_immutable BEFORE UPDATE OR DELETE ON loyalty_ledger FOR EACH ROW EXECUTE FUNCTION prevent_mutation();

DO $$
DECLARE t text;
BEGIN
    FOREACH t IN ARRAY ARRAY['coupons','coupon_redemptions','loyalty_accounts','loyalty_ledger']
    LOOP
        EXECUTE format('ALTER TABLE %I ENABLE ROW LEVEL SECURITY', t);
        EXECUTE format('ALTER TABLE %I FORCE ROW LEVEL SECURITY', t);
        EXECUTE format('CREATE POLICY store_isolation ON %I AS PERMISSIVE FOR ALL TO freshmart_app '
                       'USING (store_id = app_store_id()) WITH CHECK (store_id = app_store_id())', t);
    END LOOP;
END $$;
GRANT SELECT, INSERT, UPDATE ON coupons, coupon_redemptions, loyalty_accounts TO freshmart_app;     -- no DELETE anywhere
GRANT SELECT, INSERT ON loyalty_ledger TO freshmart_app;                                              -- append-only
