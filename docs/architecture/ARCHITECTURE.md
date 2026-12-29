# System Architecture (Phase 0 draft)

## 1. Repository / environment assessment (2026-12-29)

| Item | Finding | Impact |
|---|---|---|
| Repo `D:\Project-01` | Empty, not a git repo | Greenfield; nothing to preserve. `git init` needed. |
| Java | 26.0.2 (non-LTS) | Spec says 21+ LTS. Spring Boot/Hibernate/ByteBuddy support for 26 is unverified. Install JDK 21 (or 25 LTS if Boot supports it) and pin via Maven toolchain/`maven.compiler.release`. |
| Maven | Not installed | Use Maven Wrapper (`mvnw`) generated in Phase 1; needs a JDK to bootstrap. |
| Node | 24.14.1 | OK for Vite/React. |
| Docker | Not installed | Needed for PostgreSQL+pgvector, Redis, Testcontainers, compose. Install Docker Desktop (needs WSL2/virtualization, licence check). |
| PostgreSQL/psql, Redis | Not installed | Run via Docker only (no host install). |
| Python 3.11 | Present | Usable for scripts / load-test tooling. |

**Phase 1 is blocked on**: JDK 21, Docker Desktop. Both are installs on the user's machine and need explicit approval.

## 2. Style: modular monolith

One Spring Boot deployable, package-per-module under `com.freshmart`. Rules enforced by ArchUnit tests:

* Domain modules (`order`, `inventory`, `payment`, `finance`, `loyalty`, `coupon`) **must not** import `whatsapp`, `ai`, `search`.
* `whatsapp` and `ai` depend on domain **application services** only (ports), never repositories.
* Cross-module calls go through a module's public `api` package; entities are package-private.
* Every business table carries `store_id`; a `StoreContext` is resolved from the authenticated principal (admin) or the WhatsApp phone-number-id → store mapping (customer), never from request parameters.

```
 Meta Cloud API ──webhook──▶ whatsapp.inbound ─▶ whatsapp_webhook_events (persist first, verify HMAC on raw body)
                                   │ async, idempotent consumer
                                   ▼
                       conversation (state machine) ──▶ ai.* (optional, structured JSON, advisory only)
                                   │ commands
                                   ▼
        cart ─▶ order ─▶ payment(PENDING_VERIFICATION) ─▶ reconciliation (staff verifies) ─▶ ledger
          │        │            ▲
          ▼        ▼            └── PaymentProvider port (manual UPI/bank now; gateway later)
      inventory (reservations, movements)       finance / analytics (read models)
                                   ▲
 React admin dashboard ── REST (session+MFA, RBAC, object-level checks) ──┘
```

## 3. Key design decisions (summary; full list in ARCHITECTURE_DECISIONS.md)

* **Authoritative store = PostgreSQL.** Redis only for carts-as-cache, rate limits, short reservation hints, catalogue cache. Loss of Redis loses nothing financial.
* **Money** = `NUMERIC(14,2)` + Java `BigDecimal` with explicit `RoundingMode.HALF_UP`; paise-level tax lines stored per order item. Ledger is append-only, double-entry style (debit/credit, balanced per `journal_id`).
* **Quantities** stored in canonical base units (grams / ml / pieces) as `NUMERIC(14,3)`; conversion in one `Quantity` value-object.
* **Inventory concurrency**: `SELECT … FOR UPDATE` on inventory row (or conditional `UPDATE … WHERE available >= :q`) inside the reservation transaction; reservations have `expires_at`, swept by scheduler with `FOR UPDATE SKIP LOCKED`.
* **Idempotency**: unique keys on `whatsapp_messages.wa_message_id`, `whatsapp_webhook_events.event_key`, `payments(store_id, external_ref)`, `orders(store_id, order_number)`, loyalty/coupon ledgers keyed by `(order_id, kind)`.
* **Payment state machine** (server-enforced): `INITIATED → REPORTED → VERIFIED | REJECTED`; `VERIFIED → REFUND_PENDING → REFUNDED`. Only a `FINANCE`/`OWNER` principal with MFA-fresh session can move to `VERIFIED`. No code path from WhatsApp/AI/webhook-from-customer reaches `VERIFIED`.
* **AI is advisory**: LLM output → strict JSON schema → deterministic resolver maps to product IDs from the DB → normal cart service validates. LLM never sees phone/address/payment data.
* **Search**: hybrid ranking (SKU/exact → alias → FTS → trigram → pgvector) behind `VectorSearchService`; all candidates re-filtered by `store_id`, `active`, `available_stock`.
* **Multi-tenancy**: shared schema, `store_id` on every business row, composite FKs `(store_id, id)` where cross-table integrity matters, PostgreSQL Row-Level Security as defence-in-depth (`SET LOCAL app.store_id`). Single store seeded at install.
* **Audit/log immutability**: `audit_logs` and `ledger_entries` get `BEFORE UPDATE/DELETE` triggers that raise; audit rows hash-chained (`prev_hash`, `row_hash`). App DB role has no UPDATE/DELETE grant on them.
* **Sensitive data**: field-level AES-GCM (envelope encryption; KEK from env/KMS, DEK per column family) for phone, address, bank details; blind-index (HMAC) column for phone lookup.

## 4. Deployment topology (target)

Nginx (TLS, headers, rate limit) → Spring Boot container (non-root, distroless/temurin-jre) → PostgreSQL+pgvector, Redis on private network only. Dashboard served as static assets by Nginx. Backups: encrypted `pg_dump`/WAL to India-region object storage with restore drill. Logs → centralized store in India with 180-day retention (CERT-In) separate from app audit retention.
