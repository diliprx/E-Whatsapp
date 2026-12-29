# Database Design (Phase 0 draft)

PostgreSQL 16+ with `pgvector`, `pg_trgm`, `pgcrypto`, `citext`. Flyway migrations `V001__…` onward; applied migrations are never edited.

## Conventions
* PK `id UUID` (UUIDv7 generated app-side for index locality). Every business table: `store_id UUID NOT NULL REFERENCES stores(id)`, `created_at/updated_at TIMESTAMPTZ`, `version BIGINT` (optimistic lock) where mutable.
* Money `NUMERIC(14,2)`; quantities `NUMERIC(14,3)` in base units; rates `NUMERIC(6,3)`. No `float/double` anywhere (CI grep + ArchUnit).
* Enums as `TEXT` + `CHECK` (easier migrations than PG enums).
* Time stored UTC; business day computed in `Asia/Kolkata`.
* Append-only tables (trigger-enforced): `audit_logs`, `ledger_entries`, `inventory_movements`, `payment_events`, `order_status_history`, `loyalty_transactions`, `product_price_history`, `security_events`.
* RLS on all store-scoped tables as defence in depth.

## Domain groups and key relationships
| Group | Tables | Notes |
|---|---|---|
| Identity | stores, users, roles, permissions, user_roles, customers, customer_consents, customer_addresses | `customers.phone_enc` (AES-GCM) + `phone_hash` (HMAC, unique per store). Addresses encrypted; delivery staff see address only for orders assigned to them. |
| Catalogue | categories, products, product_translations(5 langs), product_aliases, product_price_history, product_embeddings | `product_aliases(store_id, alias_norm)` unique-ish w/ trigram GIN; translations unique `(product_id, lang)`; `reviewed_by_human` flag for transactional text. |
| Inventory | inventory (1:1 product), inventory_movements, suppliers, supplier_purchases(+items), stock_adjustments, spoilage_records, stock_reservations | `CHECK (available_qty >= 0)`; reservation `expires_at` partial index on `status='ACTIVE'`. Corrections = compensating movements. |
| Commerce | carts, cart_items, orders, order_items, order_status_history, payments, payment_events, payment_reconciliation, refunds, fulfilments, delivery_slots, delivery_assignments | `order_items` hold immutable price/tax snapshot. `payments` unique `(store_id, external_ref)`; reconciliation unique on `bank_txn_ref` to stop double allocation. |
| Loyalty | coupons, coupon_redemptions, loyalty_accounts, loyalty_transactions | Redemption unique `(coupon_id, order_id)`; per-customer limits enforced via row lock on coupon counter. Points keyed `(order_id, kind)`. |
| Finance | expense_categories, expenses, financial_accounts, cash_reconciliation, bank_reconciliation, ledger_entries, financial_adjustments | Double-entry: `ledger_entries(journal_id, account_id, debit, credit)` with deferred constraint trigger that each journal balances. Expense edits = adjustment entries. |
| WhatsApp | whatsapp_messages, whatsapp_templates, whatsapp_webhook_events, conversation_sessions | `wa_message_id` unique; webhook raw body stored with TTL; sessions track `last_customer_msg_at` for 24-h window. |
| AI | embedding_models, product_embeddings, search_analytics, recommendation_events | `product_embeddings.embedding vector(N)` + HNSW index; `model_id` FK so re-embedding is versioned. Analytics store hashed customer id only, no raw text beyond TTL. |
| Security | audit_logs, security_events, admin_sessions, login_attempts, consent_records, data_deletion_requests | Hash-chained audit. |

> The spec lists `product_embeddings` under both CATALOGUE and AI; it is a single table owned by the `search` module.

## Indexing decisions (initial; revisit with `EXPLAIN ANALYZE`)
* `products(store_id, active, category_id)`; GIN trigram on `product_aliases.alias_norm` and `products.name_norm`; GIN tsvector on translations.
* HNSW (`vector_cosine_ops`) on `product_embeddings.embedding`, filtered by `store_id` in query.
* `orders(store_id, created_at DESC)`, `orders(store_id, status, created_at)`, `orders(customer_id, created_at DESC)`.
* `payments(store_id, status, created_at)`; partial index on `status IN ('REPORTED')` for the verification queue.
* `stock_reservations(expires_at) WHERE status='ACTIVE'`.
* `ledger_entries(store_id, account_id, posted_on)`; daily aggregate via materialised read model refreshed by scheduler (not on request path).
* Partitioning deferred for `whatsapp_messages`, `audit_logs`, `ledger_entries` until measured volume justifies (candidate: monthly range).

## Retention (to be confirmed with legal review)
Raw chat text: short TTL (default 30 days, configurable). Financial/GST records: statutory period (CGST rules generally 6 years from the due date of the annual return—**verify with CA**). Personal data erased/anonymised on request unless law requires retention; deletion workflow keeps financial rows but nulls/hashes identifiers.
