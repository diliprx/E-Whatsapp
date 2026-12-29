-- V017: customer erasure (DPDP right to erasure) and message retention.
-- Financial records (orders, payments, ledger) are kept; the personal data inside them is replaced by the literal marker 'ERASED'.

ALTER TABLE customers ADD COLUMN erased_at timestamptz;

INSERT INTO permissions(code, description) VALUES ('CUSTOMER_ERASE', 'Erase a customer''s personal data on request (irreversible)')
ON CONFLICT (code) DO NOTHING;
INSERT INTO role_permissions(role_id, permission_code) SELECT id, 'CUSTOMER_ERASE' FROM roles WHERE code = 'OWNER'
ON CONFLICT DO NOTHING;

-- An order's delivery address may only change in one way: to the erasure marker. Everything else stays frozen.
CREATE OR REPLACE FUNCTION orders_guard() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.id <> OLD.id OR NEW.store_id <> OLD.store_id OR NEW.order_no <> OLD.order_no OR NEW.customer_id <> OLD.customer_id
       OR NEW.subtotal <> OLD.subtotal OR NEW.tax_included <> OLD.tax_included OR NEW.delivery_fee <> OLD.delivery_fee OR NEW.total <> OLD.total
       OR NEW.discount_total <> OLD.discount_total
       OR NEW.fulfilment_type <> OLD.fulfilment_type OR NEW.idempotency_key <> OLD.idempotency_key
       OR NEW.delivery_distance_km IS DISTINCT FROM OLD.delivery_distance_km
       OR (NEW.address_enc IS DISTINCT FROM OLD.address_enc AND NOT (NEW.address_enc = 'ERASED' AND OLD.address_enc IS DISTINCT FROM 'ERASED')) THEN
        RAISE EXCEPTION 'order % financial or identity fields are immutable', OLD.id USING ERRCODE = 'integrity_constraint_violation';
    END IF;
    IF OLD.status IN ('DELIVERED','COMPLETED','CANCELLED','EXPIRED') AND NEW.status <> OLD.status THEN
        RAISE EXCEPTION 'order % is in a terminal state', OLD.id USING ERRCODE = 'integrity_constraint_violation';
    END IF;
    NEW.updated_at := now();
    RETURN NEW;
END $$;
