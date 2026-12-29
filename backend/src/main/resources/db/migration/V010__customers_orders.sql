-- V010: customers (PII encrypted), carts, delivery zones, orders with immutable price snapshots and a guarded state machine.

CREATE TABLE store_counters (
    store_id uuid NOT NULL REFERENCES stores(id),
    name     text NOT NULL,
    value    bigint NOT NULL DEFAULT 0 CHECK (value >= 0),
    PRIMARY KEY (store_id, name)
);

CREATE TABLE customers (
    id                uuid PRIMARY KEY,
    store_id          uuid NOT NULL REFERENCES stores(id),
    phone_hash        bytea NOT NULL,                       -- HMAC-SHA256(normalised 10-digit number): lookup without storing plaintext
    phone_enc         text NOT NULL,                        -- AES-GCM envelope
    name_enc          text,
    language          text NOT NULL DEFAULT 'en' CHECK (language IN ('en','ta','ml','te','kn','hi')),
    marketing_consent boolean NOT NULL DEFAULT false,       -- never assumed (DPDP)
    status            text NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE','BLOCKED')),
    version           bigint NOT NULL DEFAULT 0,
    created_at        timestamptz NOT NULL DEFAULT now(),
    updated_at        timestamptz NOT NULL DEFAULT now(),
    UNIQUE (store_id, phone_hash),
    UNIQUE (store_id, id)
);
CREATE TRIGGER customers_touch BEFORE UPDATE ON customers FOR EACH ROW EXECUTE FUNCTION touch_updated_at();

CREATE TABLE customer_addresses (
    id           uuid PRIMARY KEY,
    store_id     uuid NOT NULL,
    customer_id  uuid NOT NULL,
    label        text CHECK (length(label) <= 40),
    address_enc  text NOT NULL,
    pincode      text NOT NULL CHECK (pincode ~ '^[1-9][0-9]{5}$'),
    removed      boolean NOT NULL DEFAULT false,
    created_at   timestamptz NOT NULL DEFAULT now(),
    UNIQUE (store_id, id),
    FOREIGN KEY (store_id, customer_id) REFERENCES customers(store_id, id)
);

CREATE TABLE delivery_zones (
    id          uuid PRIMARY KEY,
    store_id    uuid NOT NULL REFERENCES stores(id),
    name        text NOT NULL CHECK (length(name) BETWEEN 1 AND 80),
    pincodes    text[] NOT NULL CHECK (cardinality(pincodes) BETWEEN 1 AND 200),
    fee         numeric(14,2) NOT NULL CHECK (fee >= 0 AND fee <= 10000),
    min_order   numeric(14,2) NOT NULL DEFAULT 0 CHECK (min_order >= 0),
    free_above  numeric(14,2) CHECK (free_above > 0),
    active      boolean NOT NULL DEFAULT true,
    created_at  timestamptz NOT NULL DEFAULT now(),
    updated_at  timestamptz NOT NULL DEFAULT now(),
    UNIQUE (store_id, id)
);
CREATE TRIGGER zones_touch BEFORE UPDATE ON delivery_zones FOR EACH ROW EXECUTE FUNCTION touch_updated_at();

CREATE TABLE carts (
    id          uuid PRIMARY KEY,
    store_id    uuid NOT NULL,
    customer_id uuid NOT NULL,
    updated_at  timestamptz NOT NULL DEFAULT now(),
    UNIQUE (store_id, customer_id),
    UNIQUE (store_id, id),
    FOREIGN KEY (store_id, customer_id) REFERENCES customers(store_id, id)
);

-- A cart stores intent only (product + quantity). It never stores a price: prices are read server-side at pricing time.
CREATE TABLE cart_items (
    cart_id     uuid NOT NULL,
    store_id    uuid NOT NULL,
    product_id  uuid NOT NULL,
    quantity    numeric(14,3) NOT NULL CHECK (quantity > 0),
    PRIMARY KEY (cart_id, product_id),
    FOREIGN KEY (store_id, cart_id) REFERENCES carts(store_id, id) ON DELETE CASCADE,
    FOREIGN KEY (store_id, product_id) REFERENCES products(store_id, id)
);

CREATE TABLE orders (
    id                uuid PRIMARY KEY,
    store_id          uuid NOT NULL REFERENCES stores(id),
    order_no          text NOT NULL,
    customer_id       uuid NOT NULL,
    status            text NOT NULL CHECK (status IN ('PENDING_PAYMENT','CONFIRMED','PREPARING','READY','OUT_FOR_DELIVERY','DELIVERY_FAILED',
                                                       'DELIVERED','COMPLETED','CANCELLED','EXPIRED')),
    fulfilment_type   text NOT NULL CHECK (fulfilment_type IN ('PICKUP','DELIVERY')),
    address_enc       text,
    delivery_pincode  text,
    zone_id           uuid,
    subtotal          numeric(14,2) NOT NULL CHECK (subtotal >= 0),
    tax_included      numeric(14,2) NOT NULL CHECK (tax_included >= 0),
    delivery_fee      numeric(14,2) NOT NULL CHECK (delivery_fee >= 0),
    total             numeric(14,2) NOT NULL CHECK (total > 0),
    idempotency_key   text NOT NULL CHECK (length(idempotency_key) BETWEEN 8 AND 100),
    expires_at        timestamptz NOT NULL,
    assigned_to       uuid,
    refund_required   boolean NOT NULL DEFAULT false,
    payment_ref       text,
    cancel_reason     text CHECK (length(cancel_reason) <= 300),
    version           bigint NOT NULL DEFAULT 0,
    created_at        timestamptz NOT NULL DEFAULT now(),
    updated_at        timestamptz NOT NULL DEFAULT now(),
    UNIQUE (store_id, order_no),
    UNIQUE (store_id, idempotency_key),
    UNIQUE (store_id, id),
    FOREIGN KEY (store_id, customer_id) REFERENCES customers(store_id, id),
    CHECK (total = subtotal + delivery_fee),
    CHECK ((fulfilment_type = 'DELIVERY' AND address_enc IS NOT NULL AND delivery_pincode IS NOT NULL) OR (fulfilment_type = 'PICKUP' AND delivery_fee = 0))
);
CREATE INDEX orders_status ON orders(store_id, status, created_at DESC);
CREATE INDEX orders_customer ON orders(store_id, customer_id, created_at DESC);
CREATE INDEX orders_pending_due ON orders(expires_at) WHERE status = 'PENDING_PAYMENT';

-- Money and identity of an order are frozen at checkout; terminal states are final.
CREATE FUNCTION orders_guard() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.id <> OLD.id OR NEW.store_id <> OLD.store_id OR NEW.order_no <> OLD.order_no OR NEW.customer_id <> OLD.customer_id
       OR NEW.subtotal <> OLD.subtotal OR NEW.tax_included <> OLD.tax_included OR NEW.delivery_fee <> OLD.delivery_fee OR NEW.total <> OLD.total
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
CREATE TRIGGER orders_guard_trg BEFORE UPDATE ON orders FOR EACH ROW EXECUTE FUNCTION orders_guard();
CREATE TRIGGER orders_no_delete BEFORE DELETE ON orders FOR EACH ROW EXECUTE FUNCTION prevent_mutation();

CREATE TABLE order_items (
    id              uuid PRIMARY KEY,
    store_id        uuid NOT NULL,
    order_id        uuid NOT NULL,
    product_id      uuid NOT NULL,
    sku             text NOT NULL,
    name            text NOT NULL,
    unit_type       text NOT NULL,
    quantity        numeric(14,3) NOT NULL CHECK (quantity > 0),        -- base units
    price_unit_qty  numeric(14,3) NOT NULL CHECK (price_unit_qty > 0),
    unit_price      numeric(14,2) NOT NULL CHECK (unit_price >= 0),
    line_total      numeric(14,2) NOT NULL CHECK (line_total >= 0),
    tax_class       text NOT NULL,
    gst_rate        numeric(5,2),
    hsn_code        text,
    line_tax        numeric(14,2) NOT NULL CHECK (line_tax >= 0),
    reservation_id  uuid,
    FOREIGN KEY (store_id, order_id) REFERENCES orders(store_id, id),
    FOREIGN KEY (store_id, product_id) REFERENCES products(store_id, id)
);
CREATE INDEX order_items_order ON order_items(store_id, order_id);
CREATE TRIGGER order_items_immutable BEFORE UPDATE OR DELETE ON order_items FOR EACH ROW EXECUTE FUNCTION prevent_mutation();

CREATE TABLE order_status_history (
    id           uuid PRIMARY KEY,
    store_id     uuid NOT NULL,
    order_id     uuid NOT NULL,
    from_status  text,
    to_status    text NOT NULL,
    actor        text NOT NULL,
    note         text CHECK (length(note) <= 300),
    created_at   timestamptz NOT NULL DEFAULT now(),
    FOREIGN KEY (store_id, order_id) REFERENCES orders(store_id, id)
);
CREATE INDEX order_history_order ON order_status_history(store_id, order_id, created_at);
CREATE TRIGGER order_history_immutable BEFORE UPDATE OR DELETE ON order_status_history FOR EACH ROW EXECUTE FUNCTION prevent_mutation();

DO $$
DECLARE t text;
BEGIN
    FOREACH t IN ARRAY ARRAY['store_counters','customers','customer_addresses','delivery_zones','carts','cart_items','orders','order_items','order_status_history']
    LOOP
        EXECUTE format('ALTER TABLE %I ENABLE ROW LEVEL SECURITY', t);
        EXECUTE format('ALTER TABLE %I FORCE ROW LEVEL SECURITY', t);
        EXECUTE format('CREATE POLICY store_isolation ON %I AS PERMISSIVE FOR ALL TO freshmart_app '
                       'USING (store_id = app_store_id()) WITH CHECK (store_id = app_store_id())', t);
    END LOOP;
END $$;

GRANT SELECT, INSERT, UPDATE         ON store_counters, customers, customer_addresses, delivery_zones, orders TO freshmart_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON carts, cart_items TO freshmart_app;
GRANT SELECT, INSERT                 ON order_items, order_status_history TO freshmart_app;
