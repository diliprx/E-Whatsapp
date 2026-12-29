-- V006: the single initial store. Values come from Flyway placeholders (STORE_SLUG / STORE_NAME env), never hardcoded.
-- FlywayPlaceholderGuard rejects quotes/odd characters in these values BEFORE migration runs (no SQL injection via env).
INSERT INTO stores(slug, display_name) VALUES ('${default_store_slug}', '${default_store_name}')
ON CONFLICT (slug) DO NOTHING;
