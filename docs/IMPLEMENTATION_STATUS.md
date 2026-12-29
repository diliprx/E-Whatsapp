# Implementation Status

Last updated: 2026-12-29 (end of Phase 1)

## Phase 1 — Backend foundation: **complete; all Phase 1 exit criteria pass** (limits listed below)

### Exit criteria and evidence

| Criterion | Result | Evidence |
|---|---|---|
| `mvn verify` green | PASS | `./mvnw clean verify`: 22 unit/architecture + 58 integration = **80 tests, 0 failures**, BUILD SUCCESS (2026-12-29) |
| RBAC matrix test | PASS | `RbacMatrixIT` (7 roles x 5 endpoints, step-up, denial logging) |
| No secrets in repo | PASS | gitleaks on staged content: *no leaks*; `.env` gitignored and untracked; Trivy filesystem scan: 0 HIGH/CRITICAL dependency vulnerabilities |
| App roles without BYPASSRLS; transaction-scoped store context | PASS | `MigrationIT`, `TenantIsolationIT` |
| MFA required for OWNER and FINANCE | PASS | `AuthFlowIT`; `MigrationIT` (`roles.mfa_required` = OWNER, FINANCE_STAFF) |
| Actuator / management protected | PASS | `EdgeSecurityIT` (only liveness and readiness are public, no details) |
| Runs on the real compose stack | PASS | App started with `.env` + `dev` profile against compose PostgreSQL/Redis: readiness UP in ~8 s, migrations 001–006 all successful, anonymous `/actuator/env` gave 401, login without CSRF gave 403 |

### Implemented
* Git repository (`main`, **nothing committed yet**, files staged) with a secure `.gitignore`; Maven Wrapper (Maven 3.9.16, SHA-256 pinned); build enforces Java 21.
* `docker-compose.yml`: `pgvector/pgvector:pg17` + `redis:7.4-alpine`, loopback-only ports, password-protected Redis, role-bootstrap script, random dev secrets from `scripts/init-dev-env.ps1`.
* Spring Boot 4.2.1 modular monolith: `common`, `config`, `store`, `security`, `audit`, `identity`; ArchUnit rules also bind future modules.
* Flyway V001–V006: tenant helper functions; identity, RBAC, MFA, session and login-attempt tables; tamper-evident `audit_logs` (hash chain computed by a trigger); `security_events`; forced RLS plus explicit least-privilege grants; role/permission seed; store seed.
* Authentication: Argon2id; DB-backed opaque sessions; CSRF; TOTP MFA (secrets AES-GCM encrypted) with recovery codes; forced password change; throttling/lockout; per-IP Redis rate limit; session rotation; idle and absolute expiry; MFA step-up guard.
* Error handling (RFC 9457), security headers, closed CORS by default, request-id correlation.

### APIs (all under `/api/v1`)
`GET auth/csrf` · `POST auth/login` · `POST auth/mfa/enroll/start|confirm` · `POST auth/mfa/verify` (also used for step-up) · `POST auth/password` · `POST auth/logout` · `GET auth/me` ·
`GET|POST admin/users` · `PUT admin/users/{id}/roles` · `POST admin/users/{id}/disable|enable|reset-mfa|reset-password` · `GET admin/audit-logs` · `GET admin/security-events` ·
`GET /actuator/health/liveness|readiness` (public); every other actuator endpoint needs `ACTUATOR_VIEW`.

### Files
Root: `.gitignore .gitattributes .env.example docker-compose.yml README.md SECURITY.md .github/workflows/ci.yml scripts/init-dev-env.ps1 infrastructure/docker/postgres/initdb/01-roles.sh`; `backend/` (pom, wrapper, `src/main`, `src/test`). Docs updated: ADR-002 and ADR-010 revised, ADR-015–020 added, `SECURITY_REVIEW.md`, `REQUIREMENTS_TRACEABILITY.md`, this file.

### Deviations from the brief (deliberate, documented)
* Spring Boot **4.2.1** rather than 3.x (ADR-002). Sessions are DB-backed rather than Redis-backed (ADR-010). OpenAPI serves JSON only (no Swagger UI) and only under the `dev` profile.
* MFA is enforced for roles flagged `mfa_required`: OWNER and FINANCE_STAFF, as requested. MANAGER is not MFA-required; a new migration can change that.
* **"Payment verification separately authorised and audited":** the permission matrix (`PAYMENT_VERIFY` only for OWNER and FINANCE_STAFF), the MFA step-up guard and the audit infrastructure are done and tested. The payment verification feature and its payment-specific audit entries are Phase 4, so this requirement is only partly delivered.
* **"No AI authority over prices, inventory or payments":** no AI code exists yet. ArchUnit rules are in place for when it does.

### Not done or unverified (honest list)
* CI workflow has never run (no remote). No SBOM, SAST, DAST, container-image scan, Dockerfile, Nginx/TLS, backups, monitoring or load test.
* React dashboard not started.
* Residual risks 1–10 in `docs/SECURITY_REVIEW.md` are open; four findings (F-01 to F-04) were found and fixed during this phase.
* Nothing deployed; no WhatsApp or payment accounts connected; no real data used.

### Local environment notes
* `mvnw` needs `JAVA_HOME` pointing at JDK 21 (the enforcer rejects other JDKs). The JVM is pinned to UTC because the Windows legacy zone id `Asia/Calcutta` is rejected by PostgreSQL.
* The dev compose stack started in this session is still running; it holds only the seeded store and reference data (no users).

### External setup required next
None for Phase 2. Phase 5 needs the Meta items in `docs/operations/EXTERNAL_PREREQUISITES.md`.

### Next phase
**Phase 2 — Catalogue and inventory:** products, five-language translations and aliases, price history, inventory movement ledger, reservations with expiry, and oversell concurrency tests.

## Phase 0 — Repository and requirements audit: documents complete

Architecture, database design, threat model, compliance register, traceability matrix, ADRs and external prerequisites were written on 2026-12-29. Two date claims from the brief (DPDP main obligations about 13 May 2027; E-Commerce Amendment Rules 2026 effective 1 Jan 2027) were cross-checked against secondary sources only, so confirm them in the e-Gazette. No compliance row is evidenced yet.

## Roadmap

| Phase | Scope | Exit criteria | Status |
|---|---|---|---|
| 1 | Foundation: Boot skeleton, identity/security/audit schema, Argon2id + MFA + RBAC, store context, error handling, Actuator lockdown, Testcontainers ITs, CI skeleton | `mvn verify` green, RBAC matrix test, no secrets in repo | **Done** |
| 2 | Catalogue, translations, aliases, price history, inventory, movements, reservations | Oversell concurrency test passes | Next |
| 3 | Customers, carts, pricing engine, checkout snapshot, order state machine, fulfilment | Golden pricing tests | – |
| 4 | Payments (manual), reconciliation, expenses, purchases, ledger, COGS, reports | Ledger balances; no unverified to PAID | – |
| 5 | WhatsApp gateway, webhook, conversation engine, templates, handover | Signature/replay tests; Meta sandbox evidence | – |
| 6 | pgvector, hybrid search, AI pipeline, injection tests | Fallback works with AI off | – |
| 7 | Coupons, loyalty, consent-aware campaigns | Race tests | – |
| 8 | React dashboard (22 pages) | UI + accessibility tests | – |
| 9 | Security and compliance review, ZAP, legal checklist | No open critical/high | – |
| 10 | Production images, TLS, monitoring, backups + restore drill, load test, pilot | Targets from section 17 measured | – |

---

## Phase 2 - Catalogue and inventory (2026-12-29)

**Status: implemented; exit criterion (oversell concurrency test) PASSES. 110/110 tests green (`./mvnw clean verify`: 28 unit/arch + 82 IT).**

### Decision: MANAGER now requires MFA
MANAGER changes prices, stock and orders, so `V007` sets `roles.mfa_required = true` for MANAGER (OWNER, FINANCE_STAFF, MANAGER). MANAGER still has no finance, payment-verify, refund, user-admin, audit or actuator access. Tests updated (`MigrationIT`, `RbacMatrixIT`, `TenantIsolationIT`).

### Delivered
- **Migrations:** V007 (MANAGER MFA), V008 (categories, products, product_translations, product_aliases, product_price_history), V009 (suppliers, inventory, inventory_movements, stock_reservations, reservation_guard trigger). All have `store_id`, FORCE RLS and explicit grants; price history and movements are append-only (trigger + INSERT/SELECT-only grants).
- **Units:** `Unit`/`UnitType`/`Quantity` - exact BigDecimal conversion to base units (g/ml/piece), no silent rounding, dimension mismatch refused.
- **Catalogue APIs** (`/api/v1/admin/catalogue`): categories, products, price update, daily price sheet (all-or-nothing, >50% change needs `confirmLargeChange`), price history, 5-language translations (+ human-review flag), aliases (NFKC-normalised, Tanglish/regional), literal-wildcard search. Price changes need `PRICE_UPDATE` + fresh MFA, write history and audit in one transaction. Cost price is hidden from roles without `PRODUCT_MANAGE`/`FINANCE_VIEW`. GST: TAXABLE needs a rate, EXEMPT/UNCONFIGURED must not have one.
- **Inventory APIs** (`/api/v1/admin/inventory`): stock list with low-stock flag, adjust (OPENING/RECEIPT/RETURN/SPOILAGE/ADJUSTMENT_UP/DOWN with mandatory reason + optional idempotency key), reorder threshold, movement ledger. Reserved stock can never be removed.
- **Reservations** (`ReservationService`, internal API for Phase 3): idempotent reserve, release, commit (exactly once), expiry sweep (`FOR UPDATE SKIP LOCKED`, per-store via `TenantScheduler`, 30 s job, disabled in tests).
- **Suppliers:** CRUD with AES-GCM-encrypted phone (AAD `supplier:<id>`).

### Tests added (+30)
`QuantityTest` 6, `CatalogueIT` 11, `InventoryIT` 13 - including 2 buyers/last unit (exactly 1 wins), 40 threads x 500 g on 10 kg (exactly 20 win, reserved == on_hand), concurrent spoilage vs reservation (exactly the 4 free units removable), commit-vs-expiry race x10, idempotent reserve, DB-level CHECK/immutability, tenant isolation.

### Honest gaps (not done, not claimed)
- No **supplier_purchases / purchase items** or separate `stock_adjustments` / `spoilage_records` tables: receipts, adjustments and spoilage are movement types in the ledger. Purchase-cost capture (for COGS) is deferred to Phase 5 (finance).
- No HSN/GST **calculation** yet (fields only); tax classification per SKU needs the CA sign-off in COMPLIANCE_REGISTER.
- No product images/upload, no embeddings/vector search (Phase 6), no CSV import.
- No dashboard UI (Phase 9). Movement keyset paging uses `before` timestamp only.
- Low-stock alerts are a query flag, not notifications.
- Reservation expiry job tested by calling the service directly, not by the scheduler thread.

### Test-found issues fixed during the phase
- Jackson 3 rejects a missing primitive `boolean` in request records -> use `Boolean` (affects any new DTO).
- Java text block stripped the space before `FROM` -> broken SQL (caught by IT).
- A test leaked a session-level `app.store_id` onto a pooled connection; the Phase 1 isolation tests caught it. Test-side tenant reads now go through `TestDb`.

---

## Phase 3 - Customers, carts, pricing, checkout, orders, fulfilment (2026-12-29)

**Status: implemented; exit criterion (golden pricing tests) PASSES. 136/136 tests green (`./mvnw clean verify`: 36 unit/arch + 100 IT).**

### Delivered
- **V010:** store_counters (gapless order numbers), customers (phone HMAC + AES-GCM phone/name), customer_addresses (encrypted), delivery_zones, carts/cart_items (no prices), orders, order_items (immutable snapshot), order_status_history (append-only). FORCE RLS + explicit grants. `orders_guard` trigger freezes money/identity columns and terminal states; CHECKs enforce `total = subtotal + delivery_fee`.
- **PricingEngine** (pure): line = unit_price x base_qty / price_unit_qty, HALF_UP once per line; prices are GST-inclusive (tax is informational, never added); subtotal = sum of rounded lines; delivery fee/minimum/free-above from the server-side zone. Products with `UNCONFIGURED` tax cannot be sold.
- **CartService / OrderService.checkout:** server-side price snapshot, idempotent (8-100 char key, cannot be borrowed by another customer), reserves stock per line (all-or-nothing, rolls back order number too), consumes cart. 30-minute payment window (`app.commerce.payment-window-minutes`).
- **State machine** (`OrderStatus`): PENDING_PAYMENT -> CONFIRMED (system only via `confirmPayment`, for Phase 4) -> PREPARING -> READY -> OUT_FOR_DELIVERY/COMPLETED -> DELIVERED; DELIVERY_FAILED; CANCELLED; EXPIRED. Every transition is a compare-and-set; stock side effects happen once. Cancel of an unpaid order releases stock; cancel of a paid order restocks and sets `refund_required`.
- **Fulfilment APIs** (`/api/v1/admin`): orders list/detail/status/cancel/assign; `deliveries/mine`, `deliveries/{id}`, `deliveries/{id}/status` (delivery staff see and update only orders assigned to them; others get 404); delivery-zone CRUD (`PRICE_UPDATE` + MFA); customers list (masked phone, exact-number search only).
- **OrderExpiryJob** (30 s, per store) expires unpaid orders and frees stock.

### Search quality (measured, `SearchQualityIT`)
Golden set of 23 customer-style queries over 15 products (typos, swapped/dropped letters, Tamil script and its misspellings, staff aliases and alias typos): **recall@3 = 1.00 (23/23)**, and **0 false positives** on 7 unrelated queries (English and Tamil). A first run scored 0.87 and exposed one-letter errors in short words ("tomto", "onoin", "suger"); word-level edit-distance matching (`EditDistance`, a third ranking leg) fixed it. This is a small hand-made set: grow it from real `search_misses` before trusting it on real customers.

### Tests added (+26 original, +5 quality/edit-distance)
`PricingEngineTest` 8 golden cases (hand-computed), `OrderFlowIT` 18: snapshot immune to later price change, idempotency, all-or-nothing stock failure and gapless numbering, 10 concurrent buyers for 3 units (exactly 3 win), confirm-vs-cancel race x8 (exactly one winner, stock consistent), expiry, late payment refused, delivery zone/fee/minimum/free threshold, address ownership, full delivery lifecycle with role boundaries, DB tamper refusal, PII encrypted at rest and masked.

### Honest gaps
- **No customer-facing channel yet.** Cart/checkout/customer services are internal Java APIs; the WhatsApp flow that calls them is Phase 5. No public HTTP endpoint accepts customer input in this phase.
- **Payment is not implemented.** `confirmPayment` exists and is tested, but only Phase 4 may call it after staff verification; nothing in Phase 3 lets anyone mark an order paid over HTTP. A payment arriving for an order that was cancelled/expired meanwhile is a Phase 4 reconciliation case.
- Coupons, loyalty and wallet: not started (later phase). No refund workflow (flag only). No invoices/GST invoice numbering. No delivery OTP, no slot booking, no proof-of-delivery, no live tracking.
- Customer erasure/export (DPDP rights) not yet built; PII is encrypted and minimised but there is no deletion workflow.
- GST-inclusive pricing is an assumption pending accountant sign-off. Tax-unconfigured products are blocked from sale until classified.
- Order-number counter serialises concurrent checkouts per store (acceptable for one shop; revisit for multi-shop scale).

---

## Phase 4 - Manual payments, refunds, ledger, expenses (2026-12-29) - PARTIAL by design

**Exit criteria "ledger balances; no unverified payment reaches PAID": PASS. 154/154 tests green (`./mvnw clean verify`: 38 unit/arch + 116 IT).**

### Delivered
- **V011:** `payments`, `refunds`, double-entry `ledger_journals`/`ledger_lines` (+ seeded `ledger_accounts`), `expenses`/`expense_voids`. The books are checked for balance by a deferred DB constraint at commit; journals, lines, expenses and voids are append-only; payments/refunds are forward-only state machines guarded by triggers; one bank reference can verify only one payment; one verified payment per order. Reservation expiry may now be extended (never shortened).
- **Payments:** a customer's UTR/screenshot is only a *claim* (`PaymentService.submitClaim`, internal for Phase 5). Staff with `PAYMENT_VERIFY` + fresh MFA verify against the bank/UPI statement; amount must equal the order total exactly. Verification, order confirmation (stock sold) and ledger posting are one transaction. A claim extends the order/stock hold by 4 hours so staff are not racing the 30-minute window. Staff can also record cash/UPI received at the counter (same rules). Only the payment module may call `OrderService.confirmPayment` (ArchUnit rule).
- **Refunds:** request (order staff) -> approve (owner, `REFUND_APPROVE` + MFA) -> mark paid (finance, with the real payout reference). Full refunds only. The ledger is corrected with a reversing journal. Finance cannot approve; manager cannot approve or pay.
- **Ledger and reports:** `GET /api/v1/admin/reports/ledger[?from&to]` per-account totals with a `balanced` flag (`FINANCE_VIEW`). Sales are booked net of included GST, GST payable and delivery income separately.
- **Expenses:** record (`EXPENSE_RECORD`), list (`FINANCE_VIEW`), void with reason (`EXPENSE_CORRECT` + MFA) which posts a reversing journal.

### Tests added (+18)
`PaymentFlowIT` 16 + 2 architecture rules. Includes: claim never pays an order; stock stays held 90 minutes while a claim is pending; stale staff session cannot verify; exact-amount rule (6 mismatches); one bank credit cannot verify two orders (case-insensitive); role matrix (manager/order staff refused); verification of a cancelled order rolls back completely; 10 concurrent verifiers post once; refund separation of duties and exact ledger reversal; DB refuses tampering and unbalanced journals; expenses void; ledger report balanced.

### NOT done in Phase 4 (deferred, not claimed)
- **Supplier purchases, inventory valuation and COGS.** Order lines do not snapshot cost price yet, so profit/COGS would be fiction. Needs a new migration (cost snapshot + purchase receipts) - next work item.
- **Bank/cash reconciliation** (`RECONCILIATION_MANAGE` exists as a permission only) and statement import.
- **Partial refunds, overpayment/underpayment handling.** Mismatching amounts are refused; staff must handle them outside the system.
- **Late payment on an already cancelled/expired order**: verification is refused; staff reject the claim and refund manually - no automated workflow.
- Reports are one ledger endpoint (no daily sales/profit report, no CSV export, no GST return summary). Delivery-fee GST treatment is unconfirmed (accountant).
- Opening balances/owner capital journals are not provided.

---

## Phase 4b - Purchases, COGS, reconciliation, profit reports (2026-12-29)

**Completes the Phase 4 roadmap scope. 170/170 tests green (`./mvnw clean verify`: 38 unit/arch + 132 IT).** This supersedes the "NOT done" list in the Phase 4 section above for purchases, COGS, reconciliation and the profit report.

### Delivered
- **V012:** `purchases`/`purchase_items`/`purchase_voids` (append-only), `inventory.avg_cost` (weighted average per base unit), `order_item_costs` (frozen cost of each sale), `reconciliations`, ledger account 6100 (over/short).
- **Purchases** (`/api/v1/admin/purchases`): supplier purchase (cash/bank) or opening stock (credits owner equity); increases stock, re-averages cost atomically, posts Dr Inventory / Cr Cash|Bank|Equity. Duplicate supplier invoice refused. Void (finance/owner + MFA) reverses stock, average cost and ledger, but only while the units are unsold and unreserved.
- **COGS:** at payment verification (same transaction) the cost of each line is frozen (weighted average, else the product's standard cost) and posted Dr COGS / Cr Inventory. Items with no known cost are recorded un-costed and counted in the profit report - never guessed. A paid refund reverses the cost of sale.
- **Write-offs:** spoilage / downward adjustments of costed stock post Dr Stock spoilage / Cr Inventory.
- **Reports:** `reports/profit?from&to` (revenue, COGS, gross profit and margin, write-offs, expenses, over/short, net profit, un-costed item count with a warning) and `reports/inventory-valuation` (physical value at cost vs ledger inventory balance, with the variance). `FINANCE_VIEW` only.
- **Reconciliation** (`/api/v1/admin/reconciliations`): cash or bank, as-of date, counted/statement balance vs ledger balance. Immutable; a difference needs a written explanation and can optionally post an over/short adjustment (shortage = expense). `RECONCILIATION_MANAGE` + MFA.

### Tests added (+16): `PurchasingIT`
Weighted-average arithmetic (30/kg then 40/kg -> 35/kg), opening stock to equity, invalid/duplicate purchases change nothing, role split (inventory staff can adjust stock but not spend money), void restores stock/cost/ledger, void of sold stock refused and fully rolled back, 10 concurrent receipts average exactly, COGS frozen against later price changes, standard-cost fallback, un-costed sale flagged without an invented journal, refund reverses COGS, write-offs, profit report moves by exactly the sale, valuation variance shown, reconciliation matched/variance/adjusted in both directions, database refuses tampering.

### Still NOT done / limitations
- Weighted-average cost is held to 6 decimals and recomputed per receipt, so the order of concurrent receipts can change its last digit (about 1e-6 rupee per unit). Money postings (2 decimals) are unaffected; found when CI on Linux hit a timing the Windows runs did not.
- **Bank statement import and automatic matching**: reconciliation is a manual balance comparison, not line-by-line matching.
- **Inventory ledger drift:** stock added through plain stock adjustments (OPENING/RECEIPT/ADJUSTMENT_UP/RETURN) is not posted to the ledger (no cost is known). It shows up as the *variance* in the valuation report; use purchases/opening-stock purchases to put stock on the books.
- **Cancelled-then-rejected refunds:** if a refund of a cancelled paid order is rejected, the goods are back in stock but the cost of sale stays booked until corrected by stock adjustment/reconciliation.
- **Supplier credit / accounts payable**, supplier payments, purchase returns, landed costs and batch/expiry-wise costing are not built. Purchases are paid at the time of entry (cash or bank).
- GST input credit on purchases is not tracked (accountant decision pending). No CSV/PDF export. No GST returns data.
- Weighted-average void recomputation assumes no re-costing in between (valid because sales do not change the average).

---

## Phase 5 - WhatsApp gateway and conversation engine (2026-12-29)

**198/198 tests green (`./mvnw clean verify`: 40 unit/arch + 158 IT). Built and tested against a fake Cloud API client only: NOTHING has been exchanged with Meta yet.** No WhatsApp account, token or number has been connected; real-world behaviour (payload variants, template approval, delivery) is unverified until you run it against Meta's sandbox.

### Delivered
- **V013:** `whatsapp_conversations`, `whatsapp_messages` (FORCE RLS; app role has no DELETE). Message text encrypted per row (AES-GCM, row-bound AAD). Unique `(store_id, wamid)` is the replay/duplicate guard.
- **Webhook** `GET/POST /webhooks/whatsapp`: handshake with constant-time verify-token compare (challenge restricted to `[A-Za-z0-9_-]`); every POST authenticated by HMAC-SHA256 of the raw body (`X-Hub-Signature-256`), constant-time. Unconfigured secret = 503. CSRF exempt for this path only (signature replaces it). The tenant is never taken from the payload.
- **Conversation engine** (deterministic; no AI in this phase): greeting/help, product search by name with optional quantity ("2 kg tomato"), numbered choices, quantity prompts, cart/clear, checkout with pickup or delivery (pincode checked against delivery zones), `PAID <ref>` creates a payment *claim only*, status, cancel unpaid order, language switch, `STOP` withdraws marketing consent, `AGENT` hands over to a person, 3 misunderstandings auto-hand-over. Images/audio never count as payment proof.
- **Safety:** checkout idempotency key is the WhatsApp message id (webhook retries cannot double-order); cap of 3 unpaid orders per customer (stock-hold abuse); 30 msgs/min per customer; foreign/malformed numbers ignored; business-rule refusals roll back the whole attempt and the customer gets the reason.
- **Outbox:** queued -> lease -> HTTPS send outside any DB transaction -> SENT / retry with exponential backoff / FAILED. Permanent 4xx never retried. Free-form text is refused after 24 h of customer silence (needs an approved template). Delivery receipts only move forward.
- **Order notifications** after commit (confirmed, preparing, ready, out for delivery, delivered, cancelled, expired) via an event; `orders` has no dependency on `whatsapp`.
- **Staff inbox** `/api/v1/admin/conversations` (`CUSTOMER_SUPPORT_HANDLE`): list, read thread (audited), take over, reply (only the assigned agent, only inside 24 h), release. Reply text is never written to the audit log.
- **Message catalogue** (`resources/whatsapp/messages_en.properties`); other languages fall back to English per key.

### Tests added (+28): `WhatsAppIT` (26), 2 architecture rules
Handshake; unsigned/bad/foreign-body signatures rejected with nothing stored; end-to-end order by chat -> claim -> staff verification -> notification; claim and "please confirm" text never confirm an order; delivery/pincode flow with fee; cancel releases stock; unpaid-order cap; redelivered webhook processed once; encryption at rest; foreign numbers ignored; images not proof; gibberish -> human; flood throttled; STOP audited; language fallback; outbox retry/permanent failure/24h window; receipt ordering; takeover/reply/release, assignment and RBAC.

### NOT done / limitations (be aware)
- **Not run against Meta.** Needs your Meta app (see `docs/operations/EXTERNAL_PREREQUISITES.md`). Payload shapes follow Meta's documented format but are unverified against live traffic.
- **Templates:** outside the 24 h window nothing can be sent (failed with a clear error). Order notifications to customers who have been silent >24 h need Meta-approved *template* messages: not implemented.
- **Translations:** only English text exists. ta/ml/te/kn/hi must be written/reviewed by native speakers before being added (machine translation of customer messages is not acceptable here). Customers can pick a language; messages fall back to English.
- **Free-text understanding is keyword/regex only** (English + a few greetings). Tanglish/vernacular search, typo tolerance, and AI assistance arrive in Phase 6.
- **Interactive buttons/lists, location, media download, catalogue messages:** not built (text only).
- **Webhook has no per-IP throttle** (signature check is cheap; Meta IPs are shared). Add at the edge (Nginx) in Phase 10.
- **Single-shop routing:** the webhook always maps to the default store. Multi-shop needs a verified phone-number-id -> store table.
- **Message retention/erasure policy** for chat history not yet implemented (DPDP; Phase 9). Chat text is encrypted but kept indefinitely.
- Marketing opt-in capture is not built (Phase 7); the bot only ever withdraws consent.

---

## Phase 6 - Search and advisory-AI boundary (2026-12-29)

**229/229 tests green (`./mvnw clean verify`: 54 unit/arch + 175 IT).** No external AI service, API key or paid service is used or connected.

### Delivered
- **V014:** `product_search_docs` (pgvector `vector(256)`, HNSW cosine index, FORCE RLS, derived/rebuildable) and `search_misses`.
- **Hybrid search:** trigram/exact match over product names, translations and aliases + vector similarity, fused with Reciprocal Rank Fusion. Results are EXACT or LIKELY; weak matches are not offered. Only active products. It only ranks; it never touches price, stock or payment (ArchUnit-enforced).
- **Index kept in step** with the catalogue inside the same transaction (create/update/translation/alias changes publish `ProductChanged`; `POST /api/v1/admin/search/reindex` rebuilds all).
- **Local embedder** (`hash-ngram-256-v1`): free, offline, deterministic character-n-gram hashing. Finds typos, spelling variants and partial words in any script. Swappable behind the `Embedder` port.
- **Chat integration:** when the exact search finds nothing, fuzzy matches are *offered* ("Did you mean...?", numbered). Nothing is ever added to the cart without the customer choosing, and prices always come from the server.
- **Search misses:** unmatched customer queries are counted (no customer id; phone-like/e-mail-like text never stored) and listed for staff (`/admin/search/misses`) so they can add aliases.
- **Advisory AI boundary** (`ai` package): `Advisor` port with a default that is OFF and sends nothing. A suggestion can only be an intent from a fixed list plus a short plain-text search phrase; there is no field for price/stock/payment. `AdvisorGuard` re-validates everything the model returns (rejects URLs, markup, instructions, odd characters), swallows model errors, and `Redactor` strips phone/long numbers, e-mails, links and pincodes before text could leave. The advisor is only consulted after exact and fuzzy search both fail. Its suggested phrase goes back through server search and customer confirmation.

### Search quality (measured, `SearchQualityIT`)
Golden set of 23 customer-style queries over 15 products (typos, swapped/dropped letters, Tamil script and its misspellings, staff aliases and alias typos): **recall@3 = 1.00 (23/23)**, and **0 false positives** on 7 unrelated queries (English and Tamil). A first run scored 0.87 and exposed one-letter errors in short words ("tomto", "onoin", "suger"); word-level edit-distance matching (`EditDistance`, a third ranking leg) fixed it. This is a small hand-made set: grow it from real `search_misses` before trusting it on real customers.

### Tests added (+26 original, +5 quality/edit-distance)
Embedder (4), guard/redactor/type-shape (6), `SearchIT` (10), `AdvisorIT` (4, with a hostile model double), 4 architecture rules (ai isolation, search isolation, ...).

### NOT done / limitations
- **The embedder is not semantic.** It will not know that "thakkali" means tomato or that "toor dal" relates to "pigeon pea". That knowledge comes from staff-added aliases (the misses list exists for this). A multilingual neural embedding model (local ONNX or an API) is a possible later upgrade and needs your approval, and if external, a DPDP review.
- **No real LLM is connected.** `NoAdvisor` is the only implementation. Wiring a real model needs an API key (outside git), your explicit approval of cost and of sending redacted customer text to a third party, and a prompt-injection test pass against that model. Tests use a double.
- **No transliteration engine** (Tanglish/Hinglish to native script) and no voice/image input.
- Search reads every active product's searchable words per query (fine for thousands of products; needs an indexed or cached strategy for tens of thousands).
- Staff-facing search preview and misses have no UI until Phase 8.
- AI evaluation harness / accuracy metrics are not built (nothing to evaluate without a model).

---

## Phase 7 - Coupons, loyalty points, marketing consent (2026-12-29)

**Status: implemented and tested locally. 251 tests green (`./mvnw clean verify`: 62 unit/arch + 189 IT).** Campaign SENDING is not implemented (see below). Nothing was sent to Meta.

### Delivered
- **Discount model (migration V015, unapplied before this phase):** `orders.discount_total`, derived `list_subtotal`, `order_items.line_discount`. `orders.subtotal` stays "goods the customer actually pays for", so `total = subtotal + delivery_fee`, the sales ledger entry, GST and COGS/margin reports all see the real discounted sale with no changes. Discount is frozen with the order (the order trigger now also protects it).
- **`PricingEngine` discount allocation:** discount spread over lines in proportion to value (HALF_UP, rounding remainder to the largest line, shares always add up exactly), GST recomputed on what is paid, minimum-order and free-delivery tests use the value BEFORE discount, customer always pays at least Re 1 for goods.
- **`DiscountPolicy` port** in `orders`; the `promotion` module implements it. `orders` cannot see coupons or loyalty (ArchUnit).
- **Coupons:** PERCENT (max 90%) or FLAT; min order, max discount, validity window, total limit, per-customer limit, first-order-only. Terms are immutable after creation (DB trigger); only on/off changes. Checkout locks the coupon row, so concurrent checkouts cannot exceed a limit (tested with 4 racing customers on a 1-use coupon). Lifecycle: RESERVED at checkout, CONFIRMED on verified payment, RELEASED on cancel/expiry (the use comes back).
- **Loyalty points:** 1 point per Rs 100 paid for goods (after discount), earned only when the order is delivered/collected; 1 point = Rs 1; at most 20% of an order can be paid with points (all configurable: `app.loyalty.*`). Points are deducted at checkout, restored if the order is cancelled/expires. Append-only ledger, balance can never go negative (DB CHECK), earn/redeem/restore each happen at most once per order (unique index).
- **Staff:** `COUPON_MANAGE` (managers/owner): create coupon (fresh MFA), switch on/off, usage and redemptions; view a customer's points; adjust points (fresh MFA, reason >= 5 chars, +-1000 max, audited, cannot overdraw).
- **WhatsApp:** `CHECKOUT SAVE10`, `CHECKOUT POINTS`, `CHECKOUT SAVE10 POINTS`; `POINTS` shows balance; the order summary shows the discount. `SUBSCRIBE` opts in to promotions (the customer's own act, audit-logged), `STOP` withdraws. Consent is never assumed or set by staff.
- `GET /api/v1/admin/marketing/audience` = number of opted-in customers (and `sendingImplemented:false`).
- Coupon codes: unknown / switched-off / expired / not-yet-valid all return the same message, so codes cannot be probed.

### Tests added (+25): `PromotionIT` (14), `DiscountPricingTest` (6), 2 architecture rules, plus the migration count
Includes: discounted payment accepted at the discounted amount only; the ledger's sales revenue equals the discounted figure; cancel releases coupon and restores points; per-customer / total / first-order / minimum-order rules; concurrent single-use coupon; frozen terms and append-only ledger enforced by the database; RBAC and stale-MFA refusal; points spent, restored and earned exactly once; consent grant/withdraw with audit.

### NOT done / limitations (be aware)
- **Campaign sending is NOT implemented.** Broadcasts to opted-in customers need Meta-approved message templates, template management and per-recipient delivery tracking; only the opt-in audience count exists.
- No throttling of repeated wrong coupon codes per customer/IP yet (the generic message limits information but not guessing speed). Planned with edge rate limits (Phase 10).
- Coupons apply to the whole basket only: no product/category-specific coupons, no customer-targeted or single-person codes, no stacking of two coupons.
- Points do not expire; no tiers or referral bonus.
- Refunds of a delivered order are not supported (partial refunds are a deferred item), so points earned on a later-refunded sale are not clawed back, and a coupon on such an order is not re-credited.
- Admin screens are not built (Phase 8); everything here is API + WhatsApp only.
- Customer-facing text is English only (other languages fall back) until native-reviewed translations exist.
- Discount cost is not shown as its own report line: it is already netted out of sales; a "discounts given" report belongs with the dashboard.

---

## Phase 8 - Admin dashboard, first slice (2026-12-29)

**Status: first slice implemented, tested and exercised in a real browser against the real backend.** The remaining pages are NOT done (see below). 34 dashboard tests green (`npm test`), plus a production build and `npm audit` (0 vulnerabilities at install time).

### Delivered (`dashboard/`)
- React 19 + TypeScript (strict) + Vite + Tailwind; Vitest + Testing Library. A small typed API client, no global state library.
- **Sign-in flow:** password, forced password change, MFA enrolment (setup key + recovery codes shown once, Continue gated on acknowledgement), MFA verify with recovery-code fallback.
- **Orders:** list (status filter, paging, 30 s refresh), detail (items, discount, GST, totals, delivery address), advance status, cancel with reason, refund-owed warning. Payment confirmation is deliberately NOT offered here.
- **Payments:** tabs (awaiting / verified / rejected); verify with typed bank amount + reference, reject with reason; both use the MFA step-up retry. States that a customer reference/screenshot is not proof.
- **Chat inbox:** conversations, thread, take over / hand back to bot, reply; messages rendered as plain text only.
- **Catalogue:** search, price change (fresh MFA, explicit confirmation for >50% moves), "tax not set: cannot be sold" flag.
- **Stock:** shopkeeper-style units, low-stock filter, adjustments with an idempotency key per dialog.
- Menu entries and buttons follow the signed-in user's permissions (server remains the authority).
- CI job `dashboard` (npm ci, typecheck, tests, build, npm audit --audit-level=high).

### Verified against the real backend (isolated throwaway Postgres/Redis, WhatsApp unconfigured)
Real sign-in -> forced password change -> MFA enrolment with a real TOTP (recovery codes shown) -> Catalogue and Stock pages with seeded data -> large-price-change confirmation -> price change -> stock receipt. Orders, Payments and Inbox were opened and rendered their empty states with no console errors; **no real order, payment verification or chat thread was exercised in the browser** (only in component tests with a fake backend), and the stale-MFA step-up prompt was not triggered live (component-tested only). This found one real bug the fake-backend tests could not: the server clears the CSRF cookie after authentication changes and the client reused a stale cached token (fixed; regression test added).

### NOT done / limitations
- **Pages still to build (second slice):** finance (expenses, purchases, reconciliation, profit), coupons & loyalty, search misses/aliases, users & roles, delivery zones, customers, refunds, audit log viewer, reports, settings/compliance. 6 of 22+ pages exist.
- Product create/edit (beyond price), category management, translations/aliases editor, order assignment to delivery staff and manual payment recording are not in the UI yet (APIs exist).
- Browser checks were done by hand with one role (OWNER) on Chrome only. No automated end-to-end suite yet; no accessibility audit beyond labelled controls, focus handling in dialogs and keyboard operation.
- MFA setup shows the key for manual entry; no QR code (avoids an extra dependency).
- Reloading in the middle of sign-in returns to the login screen (a half-finished sign-in has no session to resume).
- UI is English only; staff-facing translation not planned until requested.
- Production serving (Nginx, CSP, HSTS) is Phase 10; the dashboard only works same-origin.

---

## Phase 8b - Tap-to-order on WhatsApp and delivery by distance (2026-12-29)

**Status: implemented and tested locally with simulated Meta webhooks. NOT yet run against real WhatsApp.** 270 backend tests green (71 unit/architecture + 199 integration), migration V016.

### Delivered
- **Ordering by tapping, no typing:** menu (category buttons, or a list if there are more than two) -> item list (9 per page, "More items" row) -> quantity list on the item (250 g ... 5 kg, 1-12 pieces, each row shows its price) -> "Add more / My cart / Checkout" buttons -> "Pick up / Home delivery" buttons. Typed commands (`2 kg tomato`, `CART`, `CHECKOUT`, `PAID ...`) still work as a fallback.
- **Security of taps:** a tap carries only an id. Quantity ids are an index into a list the server builds, never an amount; product ids are re-checked against the catalogue; malformed, stale or forged ids show the menu and change nothing (tested with 12 bad ids). Prices, stock and totals are still decided only by the server.
- **Delivery by location pin:** after "Home delivery" the customer taps a WhatsApp "Send location" button. The server computes the straight-line distance to the shop: free up to 3 km, Rs 10 for every started km beyond that, no delivery beyond 10 km (all configurable: `DELIVERY_*`). The customer sees distance + fee, may type a house number/landmark, then taps "Place order". The fee is recomputed at checkout from the stored pin; the chat never supplies it. Pins of (0,0), out of range, or non-numeric are refused.
- **Privacy:** the pin and the address are encrypted at rest; the order stores the measured distance (frozen with the order); staff see a map link plus the customer's note as plain text.
- Interactive messages fall back to their plain-text body if Meta refuses the buttons. Outbox now sends in queue order (it could reorder messages queued in the same instant).
- Pincode-zone delivery is unchanged and still used when the customer types an address.

### NOT done / limitations
- **Not tested with real WhatsApp.** The live test needs: the exposed Meta app secret reset and a new token, a public HTTPS tunnel (needs your approval), and the real shop coordinates in the environment (`DELIVERY_SHOP_LAT/LON`; none are in Git).
- **No true checkboxes or quantity steppers:** WhatsApp list messages cannot do multi-select or +/- counters. Each item is one tap to open, one tap for the amount, and "Add more" repeats. A WhatsApp Flow (real checkboxes) or a Meta catalogue (native cart with +/-) would need extra Meta setup and is not built.
- Distance is straight-line, not road distance, so far orders can be slightly under-charged.
- The category menu lists at most 9 categories (fine for fruits/vegetables, needs paging later).
- Items out of stock are still listed; the shortage is reported at checkout. Customer-visible text for the new screens is English only (other languages fall back).
- Typed multi-item lists ("2 kg tomato, 1 kg onion") are not parsed; tapping replaces that.
- The staff inbox shows a tap as its raw id (e.g. `q:<id>:3`) rather than the label.
- Delivery order assignment and the rider's view of the pin are staff-dashboard work (Phase 8 slice 2).

---

## Phase 8d - Authenticator app required for every staff account (2026-12-29)

**Decision (owner):** staff sign in with password + authenticator-app code; the SMS code option (branch `phase-8c-staff-sms-otp`, not merged) is parked because an SMS provider outage would lock everyone out. 271 backend tests green (71 unit + 200 integration).

- New setting `MFA_FOR_ALL_STAFF` (default **true**): every role, including delivery and order staff, must enrol an authenticator app at first login and enter a code on every login. Before this only OWNER, MANAGER and FINANCE_STAFF were forced. Sensitive actions still ask for a fresh code after 10 minutes. Recovery codes (shown once at enrolment) remain the fallback for a lost phone; the owner can also reset a person's authenticator.
- Test: `MandatoryMfaIT` (a delivery-staff account cannot reach the dashboard until enrolled; every later login needs a code).

**Limitations:** the setup screen shows the key for manual entry (no QR code); a staff member without a smartphone app cannot sign in; the owner losing both phone and recovery codes needs a database-level reset (runbook in Phase 10).

---

## Phase 8e - Dashboard admin pages: Staff, Audit, Customers, Delivery zones (2026-12-29)

**Status: built and unit/component tested (43 dashboard tests, build OK, `npm audit` 0 vulnerabilities). Backend unchanged: these pages use APIs that already existed and are already covered by backend tests. Not yet clicked through in a real browser against a running stack.**

- **Staff:** list, add (name, email, temporary password >= 12, role checkboxes), change roles, reset password, reset authenticator, disable/enable. No actions on your own row. Needs `USER_MANAGE`; the server still demands a fresh authenticator code and the dashboard prompts for it (step-up).
- **Audit and security:** read-only tables, newest first, "load older" paging; each tab shows only if the person holds that permission.
- **Customers:** server-masked phones, marketing-consent badge, search by full number.
- **Delivery zones:** list/add/edit pincode zones (6-digit validation, fee, minimum order, free-above, on/off).
- **Not done:** staff phone numbers (only exist on the unmerged SMS branch), audit filters and export, customer detail/orders history, erasure requests (Phase 9), distance-pricing settings editor (still env-only).

### Phase 8e, part 2: finance pages (2026-12-29)
53 dashboard tests (all green), build OK, `npm audit` 0 vulnerabilities. Backend unchanged. Staff, delivery-zone, expense/purchase cancellation and cash/bank checks use the fresh-code prompt (`sensitive`).
- **Finance:** profit (from/to), ledger/trial balance with a loud "debits and credits do NOT match" flag, stock value vs books. Every number comes from the server; un-costed sales/stock raise a visible warning.
- **Expenses:** list, record (validated 2-decimal amount, cash/bank, date not in the future), cancel with a written reason (never edit/delete).
- **Purchases and suppliers:** list, record a multi-line purchase or opening stock (stock and weighted-average cost are worked out by the server), cancel with reason (server refuses if the stock was sold), supplier add/edit.
- **Cash and bank check:** list and record a counted/statement balance against the books, optional over/short adjustment.
- **Not done:** CSV/PDF export, GST return summary, supplier payments/credit, bank statement import, partial refunds UI, a date filter on expenses/purchases lists, product picker beyond the first 100 products.
- **Not verified:** none of these pages has been clicked through in a real browser against a running backend yet.

---

## Phase 8f - Dashboard operations pages (2026-12-29)
63 dashboard tests green, build OK, `npm audit` 0 vulnerabilities. Backend unchanged (the endpoints already existed and have backend tests).
- **Coupons:** list with usage, create (code/type/min/cap/dates/limits/first-order; percent over 90 blocked before sending), stop/restart, per-coupon uses.
- **Refunds:** by status; approve/reject (REFUND_APPROVE) and mark-paid with payout reference (PAYMENT_VERIFY). Request is on the order page, only for a cancelled paid order, and has NO amount field (the server uses the verified payment).
- **Orders:** record a payment received (cash/UPI/bank, UTR format checked, amount must equal total; server re-checks), assign delivery person (active delivery staff only).
- **My deliveries:** delivery staff see only their assigned orders, start/deliver/fail.
- **Customers:** loyalty balance, history and signed adjustment with written reason.
- **Not done:** coupon edit (stop and create a new one instead), partial refunds, delivery proof (photo/OTP), route planning, marketing sends (audience count only), customer order history screen, any browser walkthrough against a running stack.

---

## Phase 9a - Customer data export, erasure and chat retention (2026-12-29)
**Status: built and tested. 277 backend tests (71 unit + 206 integration) and 64 dashboard tests green.** Migration V017. NOT a legal sign-off: the retention periods below are defaults chosen by engineering, not legal advice.

- **Export** (`GET /api/v1/admin/customers/{id}/export`, `CUSTOMER_DATA_EXPORT` + fresh authenticator code): the person's phone, name, language, consent, addresses and map pins, order list and chat text. The export is itself audited (counts only, never the data).
- **Erasure** (`POST .../erase`, `CUSTOMER_ERASE` = owner only + fresh code + typed `ERASE` + reason): phone, name, addresses, map pins, delivery addresses on orders and all chat text are replaced by the marker `ERASED`; the phone lookup hash is replaced by a random value so the same number later becomes a brand-new customer; consent off; account blocked. Refused (409) while the customer has an order in progress or an unfinished refund. Orders, payments and ledger entries remain (accounts must be kept) with the personal fields blanked. The audit entry holds counts and the reason, never the data. One database trigger exception allows an order's address to change only to `ERASED`.
- **Retention:** a daily job replaces chat text older than `RETENTION_MESSAGE_DAYS` (default 365, minimum 30) with the marker. Messages waiting to be sent are never touched.
- **Dashboard:** Customers page, "Privacy..." (download / erase with typed confirmation).
- **Not done / honest limits:** (1) Which records the law requires you to keep, and for how long (GST/accounts retention, consumer-protection records), is undecided: confirm with your accountant/lawyer before relying on erasure. (2) Customer name/phone may still exist in staff-made backups and in WhatsApp/Meta's own systems, which we cannot erase. (3) No self-service request channel for customers; a request arrives by chat/phone and staff run it. (4) Delivery pincode (6 digits, a coarse area) and order totals are kept. (5) No automatic erasure of inactive customers; no retention for orders, payments or audit logs (kept). (6) `sms_otps` (unmerged SMS branch) will need its own retention rule. (7) Migration number V017 is now taken here; the unmerged SMS branch must renumber its migration before merging.

---

## Phase 10a - Production-shaped packaging and a first security scan (2026-12-29)
**Status: images build and a full isolated stack ran locally. NOTHING IS DEPLOYED.** No domain, real certificate, hosting, monitoring or off-site backup exists.

### Delivered
- `backend/Dockerfile` (multi-stage, JRE only, non-root user), `dashboard/Dockerfile` (build, then unprivileged Nginx), `docker-compose.prod.yml` (nginx -> backend -> postgres/redis; only nginx publishes ports; database and cache on a network with no internet route; backend alone has outbound access for Meta; read-only filesystems, all Linux capabilities dropped, no-new-privileges), `infrastructure/nginx/nginx.conf` (TLS 1.2/1.3, HSTS, strict CSP, frame/MIME/referrer/permissions/COOP/CORP/COEP headers, per-address rate limits, 256 KB body cap, `/actuator` hidden, HTTP redirects to HTTPS, X-Forwarded-For overwritten so a client cannot fake its address), `scripts/backup.sh` (encrypted dump + checksum), `scripts/restore-check.sh` (restores into a throwaway container), `docs/operations/RUNBOOK.md`.
- **Ran it:** an isolated stack with throwaway random secrets and a self-signed certificate (separate Docker project, other ports, your dev database untouched). Verified through nginx: dashboard and SPA routes served; `/actuator` 404; unauthenticated API 401; HTTP to HTTPS redirect; the Meta webhook challenge answers only with the right token (wrong token 403); unsigned webhook POST refused; security headers present once.
- **Found and fixed while doing it:** webhook path in the proxy was wrong (the app serves `/webhooks/whatsapp`, not `/api/v1/...`); nginx dropped the security headers on pages that set their own `Cache-Control`; compose substituted variables from the wrong env file; nginx temp directory permissions on a read-only container.
- **OWASP ZAP baseline** (`zap-baseline.py`, passive, unauthenticated) against that stack: 63 checks passed, 0 failures, 5 low warnings (cache directives on the static shell, static assets cacheable, a "suspicious comment" in bundled library code, "modern web application" notice, COEP header). COEP added and `robots.txt`/`sitemap.xml` now return 404 after the scan; not re-scanned.

### NOT done (be clear-eyed)
- **The ZAP run is passive and unauthenticated.** It did not log in, did not attack the API, and is not an active penetration test. An authenticated active scan and a human review are still needed before real customers.
- The backup scripts were written but **not yet run end to end**; no scheduling, no off-site copy.
- No monitoring or alerting, no log shipping, no WAF/DDoS protection, no certificate automation, no staging, no load test, no SBOM.
- Image vulnerability scan: see the next note.
- The unmerged SMS branch is not part of these images.

