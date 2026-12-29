-- V008: categories, products, five-language translations, aliases, price history.
-- Money NUMERIC(14,2). Prices are per `price_unit_qty` BASE units (1000 g = per kg; 1 piece = per piece).

CREATE TABLE categories (
    id          uuid PRIMARY KEY,
    store_id    uuid NOT NULL REFERENCES stores(id),
    slug        text NOT NULL CHECK (slug ~ '^[a-z0-9][a-z0-9-]{0,58}[a-z0-9]$'),
    name        text NOT NULL CHECK (length(name) BETWEEN 1 AND 100),
    name_i18n   jsonb NOT NULL DEFAULT '{}'::jsonb CHECK (jsonb_typeof(name_i18n) = 'object'),
    sort_order  int NOT NULL DEFAULT 0,
    active      boolean NOT NULL DEFAULT true,
    version     bigint NOT NULL DEFAULT 0,
    created_at  timestamptz NOT NULL DEFAULT now(),
    updated_at  timestamptz NOT NULL DEFAULT now(),
    UNIQUE (store_id, slug),
    UNIQUE (store_id, id)
);

CREATE TABLE products (
    id               uuid PRIMARY KEY,
    store_id         uuid NOT NULL REFERENCES stores(id),
    sku              text NOT NULL CHECK (sku ~ '^[A-Za-z0-9][A-Za-z0-9._-]{0,39}$'),
    category_id      uuid NOT NULL,
    name             text NOT NULL CHECK (length(name) BETWEEN 1 AND 150),
    description      text CHECK (length(description) <= 2000),
    unit_type        text NOT NULL CHECK (unit_type IN ('WEIGHT','VOLUME','COUNT')),
    price_unit_qty   numeric(14,3) NOT NULL CHECK (price_unit_qty > 0),
    selling_price    numeric(14,2) NOT NULL CHECK (selling_price >= 0 AND selling_price <= 1000000),
    cost_price       numeric(14,2) CHECK (cost_price >= 0 AND cost_price <= 1000000),
    tax_class        text NOT NULL DEFAULT 'UNCONFIGURED' CHECK (tax_class IN ('EXEMPT','TAXABLE','UNCONFIGURED')),
    gst_rate         numeric(5,2) CHECK (gst_rate > 0 AND gst_rate <= 100),
    hsn_code         text CHECK (hsn_code ~ '^[0-9]{2,8}$'),
    image_key        text,
    active           boolean NOT NULL DEFAULT true,
    price_updated_at timestamptz NOT NULL DEFAULT now(),
    version          bigint NOT NULL DEFAULT 0,
    created_at       timestamptz NOT NULL DEFAULT now(),
    updated_at       timestamptz NOT NULL DEFAULT now(),
    UNIQUE (store_id, sku),
    UNIQUE (store_id, id),
    FOREIGN KEY (store_id, category_id) REFERENCES categories(store_id, id),
    -- A GST rate exists exactly when the product is TAXABLE (CA must confirm classification per SKU before launch).
    CHECK ((tax_class = 'TAXABLE' AND gst_rate IS NOT NULL) OR (tax_class <> 'TAXABLE' AND gst_rate IS NULL))
);
CREATE INDEX products_store_category ON products(store_id, category_id) WHERE active;
CREATE INDEX products_name_trgm ON products USING gin (lower(name) gin_trgm_ops);

CREATE TABLE product_translations (
    product_id          uuid NOT NULL,
    lang                text NOT NULL CHECK (lang IN ('en','ta','ml','te','kn','hi')),
    store_id            uuid NOT NULL,
    name                text NOT NULL CHECK (length(name) BETWEEN 1 AND 150),
    description         text CHECK (length(description) <= 2000),
    reviewed_by_human   boolean NOT NULL DEFAULT false,
    reviewed_by         uuid,
    reviewed_at         timestamptz,
    updated_at          timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (product_id, lang),
    FOREIGN KEY (store_id, product_id) REFERENCES products(store_id, id) ON DELETE CASCADE
);

CREATE TABLE product_aliases (
    id          uuid PRIMARY KEY,
    store_id    uuid NOT NULL,
    product_id  uuid NOT NULL,
    alias       text NOT NULL CHECK (length(alias) BETWEEN 1 AND 80),
    alias_norm  text NOT NULL CHECK (length(alias_norm) BETWEEN 1 AND 80),
    lang        text CHECK (lang IN ('en','ta','ml','te','kn','hi')),
    created_by  uuid,
    created_at  timestamptz NOT NULL DEFAULT now(),
    UNIQUE (store_id, product_id, alias_norm),
    FOREIGN KEY (store_id, product_id) REFERENCES products(store_id, id) ON DELETE CASCADE
);
CREATE INDEX product_aliases_norm ON product_aliases(store_id, alias_norm);
CREATE INDEX product_aliases_trgm ON product_aliases USING gin (alias_norm gin_trgm_ops);

CREATE TABLE product_price_history (
    id          uuid PRIMARY KEY,
    store_id    uuid NOT NULL,
    product_id  uuid NOT NULL,
    price_type  text NOT NULL CHECK (price_type IN ('SELLING','COST')),
    old_price   numeric(14,2),
    new_price   numeric(14,2) NOT NULL,
    reason      text CHECK (length(reason) <= 200),
    changed_by  uuid,
    changed_at  timestamptz NOT NULL DEFAULT now(),
    FOREIGN KEY (store_id, product_id) REFERENCES products(store_id, id)
);
CREATE INDEX price_history_product ON product_price_history(store_id, product_id, changed_at DESC);
CREATE TRIGGER price_history_no_mutation BEFORE UPDATE OR DELETE ON product_price_history FOR EACH ROW EXECUTE FUNCTION prevent_mutation();
CREATE TRIGGER price_history_no_truncate BEFORE TRUNCATE ON product_price_history FOR EACH STATEMENT EXECUTE FUNCTION prevent_mutation();

CREATE TRIGGER categories_touch BEFORE UPDATE ON categories FOR EACH ROW EXECUTE FUNCTION touch_updated_at();
CREATE TRIGGER products_touch BEFORE UPDATE ON products FOR EACH ROW EXECUTE FUNCTION touch_updated_at();

DO $$
DECLARE t text;
BEGIN
    FOREACH t IN ARRAY ARRAY['categories','products','product_translations','product_aliases','product_price_history']
    LOOP
        EXECUTE format('ALTER TABLE %I ENABLE ROW LEVEL SECURITY', t);
        EXECUTE format('ALTER TABLE %I FORCE ROW LEVEL SECURITY', t);
        EXECUTE format('CREATE POLICY store_isolation ON %I AS PERMISSIVE FOR ALL TO freshmart_app '
                       'USING (store_id = app_store_id()) WITH CHECK (store_id = app_store_id())', t);
    END LOOP;
END $$;

GRANT SELECT, INSERT, UPDATE         ON categories, products TO freshmart_app;      -- deactivated, never deleted
GRANT SELECT, INSERT, UPDATE, DELETE ON product_translations, product_aliases TO freshmart_app;
GRANT SELECT, INSERT                 ON product_price_history TO freshmart_app;     -- append-only
