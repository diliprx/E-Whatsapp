-- V012: purchases (stock receipts with cost), weighted-average inventory cost, COGS snapshots, cash/bank reconciliation.

INSERT INTO ledger_accounts(code, name, type) VALUES ('6100','Cash / bank over and short','EXPENSE');

-- Weighted-average cost per BASE unit (g / ml / piece). NULL = never costed.
ALTER TABLE inventory ADD COLUMN avg_cost numeric(14,6) CHECK (avg_cost >= 0);

CREATE TABLE purchases (
    id            uuid PRIMARY KEY,
    store_id      uuid NOT NULL REFERENCES stores(id),
    type          text NOT NULL CHECK (type IN ('PURCHASE','OPENING_STOCK')),
    supplier_id   uuid,
    paid_via      text NOT NULL CHECK (paid_via IN ('CASH','BANK','EQUITY')),
    invoice_no    text CHECK (length(invoice_no) BETWEEN 1 AND 60),
    purchase_date date NOT NULL,
    total         numeric(14,2) NOT NULL CHECK (total > 0),
    recorded_by   uuid NOT NULL,
    created_at    timestamptz NOT NULL DEFAULT now(),
    UNIQUE (store_id, id),
    FOREIGN KEY (store_id, supplier_id) REFERENCES suppliers(store_id, id),
    CHECK ((type = 'PURCHASE' AND supplier_id IS NOT NULL AND paid_via IN ('CASH','BANK'))
        OR (type = 'OPENING_STOCK' AND supplier_id IS NULL AND paid_via = 'EQUITY'))
);
-- The same supplier invoice cannot be entered twice.
CREATE UNIQUE INDEX purchases_invoice_once ON purchases(store_id, supplier_id, lower(invoice_no)) WHERE invoice_no IS NOT NULL;
CREATE TRIGGER purchases_immutable BEFORE UPDATE OR DELETE ON purchases FOR EACH ROW EXECUTE FUNCTION prevent_mutation();

CREATE TABLE purchase_items (
    id          uuid PRIMARY KEY,
    store_id    uuid NOT NULL,
    purchase_id uuid NOT NULL,
    product_id  uuid NOT NULL,
    quantity    numeric(14,3) NOT NULL CHECK (quantity > 0),     -- base units
    line_cost   numeric(14,2) NOT NULL CHECK (line_cost > 0),
    unit_cost   numeric(14,6) NOT NULL CHECK (unit_cost > 0),    -- per base unit, derived: line_cost / quantity
    FOREIGN KEY (store_id, purchase_id) REFERENCES purchases(store_id, id),
    FOREIGN KEY (store_id, product_id) REFERENCES products(store_id, id),
    UNIQUE (purchase_id, product_id)
);
CREATE TRIGGER purchase_items_immutable BEFORE UPDATE OR DELETE ON purchase_items FOR EACH ROW EXECUTE FUNCTION prevent_mutation();

CREATE TABLE purchase_voids (
    purchase_id uuid PRIMARY KEY,
    store_id    uuid NOT NULL,
    reason      text NOT NULL CHECK (length(reason) BETWEEN 1 AND 300),
    voided_by   uuid NOT NULL,
    created_at  timestamptz NOT NULL DEFAULT now(),
    FOREIGN KEY (store_id, purchase_id) REFERENCES purchases(store_id, id)
);
CREATE TRIGGER purchase_voids_immutable BEFORE UPDATE OR DELETE ON purchase_voids FOR EACH ROW EXECUTE FUNCTION prevent_mutation();

-- Cost of what was sold, frozen when the payment is verified. costed=false means no cost was known (reported, never guessed).
CREATE TABLE order_item_costs (
    order_id    uuid NOT NULL,
    product_id  uuid NOT NULL,
    store_id    uuid NOT NULL,
    unit_cost   numeric(14,6),
    cost_total  numeric(14,2) NOT NULL DEFAULT 0 CHECK (cost_total >= 0),
    costed      boolean NOT NULL,
    created_at  timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (order_id, product_id),
    FOREIGN KEY (store_id, order_id) REFERENCES orders(store_id, id),
    CHECK (costed OR cost_total = 0)
);
CREATE TRIGGER order_item_costs_immutable BEFORE UPDATE OR DELETE ON order_item_costs FOR EACH ROW EXECUTE FUNCTION prevent_mutation();

CREATE TABLE reconciliations (
    id                uuid PRIMARY KEY,
    store_id          uuid NOT NULL REFERENCES stores(id),
    account_code      text NOT NULL CHECK (account_code IN ('1000','1010')),
    as_of             date NOT NULL,
    statement_balance numeric(14,2) NOT NULL CHECK (statement_balance >= 0),
    ledger_balance    numeric(14,2) NOT NULL,
    difference        numeric(14,2) NOT NULL,
    status            text NOT NULL CHECK (status IN ('MATCHED','VARIANCE')),
    note              text CHECK (length(note) <= 300),
    adjustment_posted boolean NOT NULL DEFAULT false,
    performed_by      uuid NOT NULL,
    created_at        timestamptz NOT NULL DEFAULT now(),
    CHECK (difference = statement_balance - ledger_balance),
    CHECK ((difference = 0) = (status = 'MATCHED')),
    CHECK (status = 'MATCHED' OR note IS NOT NULL)
);
CREATE TRIGGER reconciliations_immutable BEFORE UPDATE OR DELETE ON reconciliations FOR EACH ROW EXECUTE FUNCTION prevent_mutation();

DO $$
DECLARE t text;
BEGIN
    FOREACH t IN ARRAY ARRAY['purchases','purchase_items','purchase_voids','order_item_costs','reconciliations']
    LOOP
        EXECUTE format('ALTER TABLE %I ENABLE ROW LEVEL SECURITY', t);
        EXECUTE format('ALTER TABLE %I FORCE ROW LEVEL SECURITY', t);
        EXECUTE format('CREATE POLICY store_isolation ON %I AS PERMISSIVE FOR ALL TO freshmart_app '
                       'USING (store_id = app_store_id()) WITH CHECK (store_id = app_store_id())', t);
    END LOOP;
END $$;
GRANT SELECT, INSERT ON purchases, purchase_items, purchase_voids, order_item_costs, reconciliations TO freshmart_app;   -- append-only
