-- Phase 8b: delivery priced by distance from the shop, for customers who share a WhatsApp location pin instead of typing an address.
-- The pin is personal data: it is stored encrypted (application-level), never in clear.

ALTER TABLE customer_addresses ADD COLUMN geo_enc text;
ALTER TABLE customer_addresses ALTER COLUMN pincode DROP NOT NULL;        -- a pin does not carry a pincode; the existing format CHECK still applies when one is given
ALTER TABLE customer_addresses ADD CONSTRAINT address_has_pincode_or_geo CHECK (pincode IS NOT NULL OR geo_enc IS NOT NULL);

ALTER TABLE orders ADD COLUMN delivery_distance_km numeric(6,2) CHECK (delivery_distance_km IS NULL OR delivery_distance_km >= 0);

-- Replace the "delivery needs an address and a pincode" rule: it now needs a pincode OR a measured distance.
DO $$
DECLARE c text;
BEGIN
    FOR c IN SELECT conname FROM pg_constraint WHERE conrelid = 'orders'::regclass AND contype = 'c' AND pg_get_constraintdef(oid) LIKE '%delivery_pincode%'
    LOOP
        EXECUTE format('ALTER TABLE orders DROP CONSTRAINT %I', c);
    END LOOP;
END $$;
ALTER TABLE orders ADD CONSTRAINT orders_fulfilment_shape CHECK (
    (fulfilment_type = 'DELIVERY' AND address_enc IS NOT NULL AND (delivery_pincode IS NOT NULL OR delivery_distance_km IS NOT NULL))
    OR (fulfilment_type = 'PICKUP' AND delivery_fee = 0));

-- The measured distance is part of what the customer was charged for, so it is frozen with the order.
CREATE OR REPLACE FUNCTION orders_guard() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.id <> OLD.id OR NEW.store_id <> OLD.store_id OR NEW.order_no <> OLD.order_no OR NEW.customer_id <> OLD.customer_id
       OR NEW.subtotal <> OLD.subtotal OR NEW.tax_included <> OLD.tax_included OR NEW.delivery_fee <> OLD.delivery_fee OR NEW.total <> OLD.total
       OR NEW.discount_total <> OLD.discount_total
       OR NEW.fulfilment_type <> OLD.fulfilment_type OR NEW.idempotency_key <> OLD.idempotency_key
       OR NEW.delivery_distance_km IS DISTINCT FROM OLD.delivery_distance_km
       OR NEW.address_enc IS DISTINCT FROM OLD.address_enc THEN
        RAISE EXCEPTION 'order % financial or identity fields are immutable', OLD.id USING ERRCODE = 'integrity_constraint_violation';
    END IF;
    IF OLD.status IN ('DELIVERED','COMPLETED','CANCELLED','EXPIRED') AND NEW.status <> OLD.status THEN
        RAISE EXCEPTION 'order % is in a terminal state', OLD.id USING ERRCODE = 'integrity_constraint_violation';
    END IF;
    NEW.updated_at := now();
    RETURN NEW;
END $$;

-- The chat gains a "confirm delivery quote" step after the customer shares a pin.
DO $$
DECLARE c text;
BEGIN
    FOR c IN SELECT conname FROM pg_constraint WHERE conrelid = 'whatsapp_conversations'::regclass AND contype = 'c' AND pg_get_constraintdef(oid) LIKE '%AWAITING_ADDRESS%'
    LOOP
        EXECUTE format('ALTER TABLE whatsapp_conversations DROP CONSTRAINT %I', c);
    END LOOP;
END $$;
ALTER TABLE whatsapp_conversations ADD CONSTRAINT whatsapp_conversations_state_check
    CHECK (state IN ('IDLE','CHOOSING_PRODUCT','ASK_QTY','CHOOSING_FULFILMENT','AWAITING_ADDRESS','CONFIRM_DELIVERY','AWAITING_PAYMENT_REF'));
