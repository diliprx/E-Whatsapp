-- V014: hybrid search support. product_search_docs is DERIVED data (rebuildable from products/translations/aliases); search_misses lists
-- customer queries nothing matched so staff can add aliases. Neither table ever holds customer identifiers.

CREATE TABLE product_search_docs (
    store_id    uuid NOT NULL,
    product_id  uuid NOT NULL,
    embedding   vector(256) NOT NULL,
    model       text NOT NULL CHECK (length(model) <= 60),
    updated_at  timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (store_id, product_id),
    FOREIGN KEY (store_id, product_id) REFERENCES products(store_id, id) ON DELETE CASCADE
);
CREATE INDEX product_search_docs_hnsw ON product_search_docs USING hnsw (embedding vector_cosine_ops);

CREATE TABLE search_misses (
    id          uuid PRIMARY KEY,
    store_id    uuid NOT NULL REFERENCES stores(id),
    query_norm  text NOT NULL CHECK (length(query_norm) BETWEEN 2 AND 80),
    hits        int NOT NULL DEFAULT 1 CHECK (hits >= 1),
    first_seen  timestamptz NOT NULL DEFAULT now(),
    last_seen   timestamptz NOT NULL DEFAULT now(),
    resolved    boolean NOT NULL DEFAULT false,
    resolved_by uuid,
    UNIQUE (store_id, query_norm)
);
CREATE INDEX search_misses_open ON search_misses(store_id, resolved, hits DESC);

DO $$
DECLARE t text;
BEGIN
    FOREACH t IN ARRAY ARRAY['product_search_docs','search_misses']
    LOOP
        EXECUTE format('ALTER TABLE %I ENABLE ROW LEVEL SECURITY', t);
        EXECUTE format('ALTER TABLE %I FORCE ROW LEVEL SECURITY', t);
        EXECUTE format('CREATE POLICY store_isolation ON %I AS PERMISSIVE FOR ALL TO freshmart_app '
                       'USING (store_id = app_store_id()) WITH CHECK (store_id = app_store_id())', t);
    END LOOP;
END $$;
GRANT SELECT, INSERT, UPDATE, DELETE ON product_search_docs TO freshmart_app;
GRANT SELECT, INSERT, UPDATE ON search_misses TO freshmart_app;
