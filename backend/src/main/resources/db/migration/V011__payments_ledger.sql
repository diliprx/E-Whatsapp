-- V011: manual payments (staff-verified), refunds, double-entry ledger, expenses.
-- A customer-submitted UTR / screenshot is a CLAIM, never proof. Only an authorised staff member comparing the bank/UPI
-- statement can verify; verification, the order confirmation and the ledger posting happen in one transaction.

-- ---- Ledger -------------------------------------------------------------------------------------------------------
CREATE TABLE ledger_accounts (
    code    text PRIMARY KEY,
    name    text NOT NULL,
    type    text NOT NULL CHECK (type IN ('ASSET','LIABILITY','EQUITY','REVENUE','EXPENSE'))
);
INSERT INTO ledger_accounts(code, name, type) VALUES
 ('1000','Cash in hand','ASSET'), ('1010','Bank / UPI receipts','ASSET'), ('1200','Inventory','ASSET'),
 ('2100','GST payable (output tax included in sales)','LIABILITY'),
 ('3000','Owner equity','EQUITY'),
 ('4000','Sales revenue (net of included GST)','REVENUE'), ('4100','Delivery income','REVENUE'),
 ('5000','Cost of goods sold','EXPENSE'), ('5100','Stock spoilage','EXPENSE'),
 ('6000','Operating expenses','EXPENSE');

CREATE TABLE ledger_journals (
    id           uuid PRIMARY KEY,
    store_id     uuid NOT NULL REFERENCES stores(id),
    ref_type     text NOT NULL CHECK (length(ref_type) BETWEEN 1 AND 40),
    ref_id       uuid NOT NULL,
    kind         text NOT NULL CHECK (length(kind) BETWEEN 1 AND 40),
    description  text NOT NULL CHECK (length(description) <= 200),
    posted_by    uuid,
    posted_at    timestamptz NOT NULL DEFAULT now(),
    UNIQUE (store_id, ref_type, ref_id, kind),          -- a business event can post at most once
    UNIQUE (store_id, id)
);

CREATE TABLE ledger_lines (
    id           uuid PRIMARY KEY,
    store_id     uuid NOT NULL,
    journal_id   uuid NOT NULL,
    account_code text NOT NULL REFERENCES ledger_accounts(code),
    debit        numeric(14,2) NOT NULL DEFAULT 0 CHECK (debit >= 0),
    credit       numeric(14,2) NOT NULL DEFAULT 0 CHECK (credit >= 0),
    FOREIGN KEY (store_id, journal_id) REFERENCES ledger_journals(store_id, id),
    CHECK ((debit > 0 AND credit = 0) OR (credit > 0 AND debit = 0))
);
CREATE INDEX ledger_lines_journal ON ledger_lines(store_id, journal_id);

-- The books must balance: checked at COMMIT for every journal touched, whatever the application does.
CREATE FUNCTION ledger_check_balance() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE d numeric; c numeric;
BEGIN
    SELECT coalesce(sum(debit),0), coalesce(sum(credit),0) INTO d, c FROM ledger_lines WHERE journal_id = NEW.journal_id;
    IF d <> c OR d = 0 THEN
        RAISE EXCEPTION 'journal % is unbalanced (debit %, credit %)', NEW.journal_id, d, c USING ERRCODE = 'integrity_constraint_violation';
    END IF;
    RETURN NULL;
END $$;
CREATE CONSTRAINT TRIGGER ledger_balance_trg AFTER INSERT ON ledger_lines DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION ledger_check_balance();
CREATE TRIGGER ledger_journals_immutable BEFORE UPDATE OR DELETE ON ledger_journals FOR EACH ROW EXECUTE FUNCTION prevent_mutation();
CREATE TRIGGER ledger_lines_immutable BEFORE UPDATE OR DELETE ON ledger_lines FOR EACH ROW EXECUTE FUNCTION prevent_mutation();

-- ---- Payments -----------------------------------------------------------------------------------------------------
CREATE TABLE payments (
    id             uuid PRIMARY KEY,
    store_id       uuid NOT NULL REFERENCES stores(id),
    order_id       uuid NOT NULL,
    source         text NOT NULL CHECK (source IN ('CUSTOMER_CLAIM','STAFF_RECORDED')),
    method         text NOT NULL CHECK (method IN ('UPI','BANK_TRANSFER','CASH')),
    status         text NOT NULL DEFAULT 'SUBMITTED' CHECK (status IN ('SUBMITTED','VERIFIED','REJECTED')),
    claimed_ref    text CHECK (claimed_ref ~ '^[A-Za-z0-9]{6,30}$'),     -- what the customer says; untrusted
    bank_reference text CHECK (bank_reference ~ '^[A-Z0-9]{6,40}$'),     -- what staff read on the bank/UPI statement
    amount         numeric(14,2) CHECK (amount > 0),
    verified_by    uuid,
    verified_at    timestamptz,
    reject_reason  text CHECK (length(reject_reason) <= 300),
    created_at     timestamptz NOT NULL DEFAULT now(),
    FOREIGN KEY (store_id, order_id) REFERENCES orders(store_id, id),
    UNIQUE (store_id, id),
    CHECK (status <> 'VERIFIED' OR (verified_by IS NOT NULL AND verified_at IS NOT NULL AND amount IS NOT NULL AND (method = 'CASH' OR bank_reference IS NOT NULL))),
    CHECK (status <> 'REJECTED' OR reject_reason IS NOT NULL)
);
CREATE UNIQUE INDEX payments_one_verified_per_order ON payments(store_id, order_id) WHERE status = 'VERIFIED';
CREATE UNIQUE INDEX payments_one_open_claim_per_order ON payments(store_id, order_id) WHERE status = 'SUBMITTED';
CREATE UNIQUE INDEX payments_bank_reference_once ON payments(store_id, bank_reference) WHERE status = 'VERIFIED' AND bank_reference IS NOT NULL;
CREATE UNIQUE INDEX payments_claimed_ref_once ON payments(store_id, claimed_ref) WHERE claimed_ref IS NOT NULL AND status <> 'REJECTED';
CREATE INDEX payments_status ON payments(store_id, status, created_at DESC);

CREATE FUNCTION payments_guard() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF OLD.status <> 'SUBMITTED' THEN
        RAISE EXCEPTION 'payment % is final', OLD.id USING ERRCODE = 'integrity_constraint_violation';
    END IF;
    IF NEW.id <> OLD.id OR NEW.order_id <> OLD.order_id OR NEW.method <> OLD.method OR NEW.source <> OLD.source
       OR NEW.claimed_ref IS DISTINCT FROM OLD.claimed_ref OR NEW.store_id <> OLD.store_id THEN
        RAISE EXCEPTION 'payment % identity fields are immutable', OLD.id USING ERRCODE = 'integrity_constraint_violation';
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER payments_guard_trg BEFORE UPDATE ON payments FOR EACH ROW EXECUTE FUNCTION payments_guard();
CREATE TRIGGER payments_no_delete BEFORE DELETE ON payments FOR EACH ROW EXECUTE FUNCTION prevent_mutation();

-- ---- Refunds ------------------------------------------------------------------------------------------------------
CREATE TABLE refunds (
    id               uuid PRIMARY KEY,
    store_id         uuid NOT NULL REFERENCES stores(id),
    order_id         uuid NOT NULL,
    payment_id       uuid NOT NULL,
    amount           numeric(14,2) NOT NULL CHECK (amount > 0),
    status           text NOT NULL DEFAULT 'REQUESTED' CHECK (status IN ('REQUESTED','APPROVED','REJECTED','PAID')),
    reason           text NOT NULL CHECK (length(reason) BETWEEN 1 AND 300),
    requested_by     uuid NOT NULL,
    decided_by       uuid,
    decided_at       timestamptz,
    self_approved    boolean NOT NULL DEFAULT false,
    decision_note    text CHECK (length(decision_note) <= 300),
    paid_by          uuid,
    paid_at          timestamptz,
    payout_reference text CHECK (payout_reference ~ '^[A-Za-z0-9]{6,40}$'),
    created_at       timestamptz NOT NULL DEFAULT now(),
    FOREIGN KEY (store_id, order_id) REFERENCES orders(store_id, id),
    FOREIGN KEY (store_id, payment_id) REFERENCES payments(store_id, id),
    UNIQUE (store_id, order_id),                         -- one full refund per order
    UNIQUE (store_id, id)
);
CREATE FUNCTION refunds_guard() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.id <> OLD.id OR NEW.order_id <> OLD.order_id OR NEW.payment_id <> OLD.payment_id OR NEW.amount <> OLD.amount
       OR NEW.requested_by <> OLD.requested_by OR NEW.store_id <> OLD.store_id THEN
        RAISE EXCEPTION 'refund % identity/amount immutable', OLD.id USING ERRCODE = 'integrity_constraint_violation';
    END IF;
    IF NEW.status <> OLD.status AND NOT ((OLD.status = 'REQUESTED' AND NEW.status IN ('APPROVED','REJECTED')) OR (OLD.status = 'APPROVED' AND NEW.status = 'PAID')) THEN
        RAISE EXCEPTION 'refund % illegal transition % -> %', OLD.id, OLD.status, NEW.status USING ERRCODE = 'integrity_constraint_violation';
    END IF;
    IF OLD.status IN ('REJECTED','PAID') THEN
        RAISE EXCEPTION 'refund % is final', OLD.id USING ERRCODE = 'integrity_constraint_violation';
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER refunds_guard_trg BEFORE UPDATE ON refunds FOR EACH ROW EXECUTE FUNCTION refunds_guard();
CREATE TRIGGER refunds_no_delete BEFORE DELETE ON refunds FOR EACH ROW EXECUTE FUNCTION prevent_mutation();

-- ---- Expenses (immutable; corrected by a void that posts a reversing journal) -------------------------------------
CREATE TABLE expenses (
    id           uuid PRIMARY KEY,
    store_id     uuid NOT NULL REFERENCES stores(id),
    category     text NOT NULL CHECK (category IN ('RENT','ELECTRICITY','SALARY','TRANSPORT','PACKAGING','MAINTENANCE','MARKETING','LICENCES','OTHER')),
    amount       numeric(14,2) NOT NULL CHECK (amount > 0 AND amount <= 10000000),
    paid_via     text NOT NULL CHECK (paid_via IN ('CASH','BANK')),
    expense_date date NOT NULL,
    description  text NOT NULL CHECK (length(description) BETWEEN 1 AND 200),
    receipt_ref  text CHECK (length(receipt_ref) <= 100),
    recorded_by  uuid NOT NULL,
    created_at   timestamptz NOT NULL DEFAULT now(),
    UNIQUE (store_id, id)
);
CREATE TRIGGER expenses_immutable BEFORE UPDATE OR DELETE ON expenses FOR EACH ROW EXECUTE FUNCTION prevent_mutation();

CREATE TABLE expense_voids (
    expense_id  uuid NOT NULL,
    store_id    uuid NOT NULL,
    reason      text NOT NULL CHECK (length(reason) BETWEEN 1 AND 300),
    voided_by   uuid NOT NULL,
    created_at  timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (expense_id),
    FOREIGN KEY (store_id, expense_id) REFERENCES expenses(store_id, id)
);
CREATE TRIGGER expense_voids_immutable BEFORE UPDATE OR DELETE ON expense_voids FOR EACH ROW EXECUTE FUNCTION prevent_mutation();

-- ---- Allow a reservation's expiry to be EXTENDED (a customer submitted payment; staff need time), never shortened -----
CREATE OR REPLACE FUNCTION reservation_guard() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF OLD.status <> 'ACTIVE' THEN
        RAISE EXCEPTION 'reservation % already resolved', OLD.id USING ERRCODE = 'integrity_constraint_violation';
    END IF;
    IF NEW.id <> OLD.id OR NEW.store_id <> OLD.store_id OR NEW.product_id <> OLD.product_id
       OR NEW.quantity <> OLD.quantity OR NEW.owner_ref <> OLD.owner_ref THEN
        RAISE EXCEPTION 'reservation % immutable fields changed', OLD.id USING ERRCODE = 'integrity_constraint_violation';
    END IF;
    IF NEW.status = 'ACTIVE' THEN
        IF NEW.expires_at < OLD.expires_at THEN
            RAISE EXCEPTION 'reservation % expiry cannot be shortened', OLD.id USING ERRCODE = 'integrity_constraint_violation';
        END IF;
    ELSIF NEW.expires_at <> OLD.expires_at THEN
        RAISE EXCEPTION 'reservation % expiry immutable on resolution', OLD.id USING ERRCODE = 'integrity_constraint_violation';
    END IF;
    RETURN NEW;
END $$;

-- ---- RLS + grants -------------------------------------------------------------------------------------------------
DO $$
DECLARE t text;
BEGIN
    FOREACH t IN ARRAY ARRAY['ledger_journals','ledger_lines','payments','refunds','expenses','expense_voids']
    LOOP
        EXECUTE format('ALTER TABLE %I ENABLE ROW LEVEL SECURITY', t);
        EXECUTE format('ALTER TABLE %I FORCE ROW LEVEL SECURITY', t);
        EXECUTE format('CREATE POLICY store_isolation ON %I AS PERMISSIVE FOR ALL TO freshmart_app '
                       'USING (store_id = app_store_id()) WITH CHECK (store_id = app_store_id())', t);
    END LOOP;
END $$;
GRANT SELECT ON ledger_accounts TO freshmart_app;
GRANT SELECT, INSERT         ON ledger_journals, ledger_lines, expenses, expense_voids TO freshmart_app;   -- append-only
GRANT SELECT, INSERT, UPDATE ON payments, refunds TO freshmart_app;                                         -- no DELETE
