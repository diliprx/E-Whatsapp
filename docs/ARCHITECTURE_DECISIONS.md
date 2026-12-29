# Architecture Decision Records

| ID | Decision | Rationale | Consequence / revisit trigger |
|---|---|---|---|
| ADR-001 | Modular monolith, one deployable | Single shop, small team; avoids distributed-systems cost | Enforce boundaries with ArchUnit; split only on measured need |
| ADR-002 | JDK 21 LTS + **Spring Boot 4.2.1** (Hibernate 7, Spring Security 7, Jackson 3, Flyway starter) | Boot 3.5 left OSS support mid-2026; 4.2.1 is the current GA on Maven Central (verified 2026-12-29). Enforcer fails builds not on Java 21 | **Updated in Phase 1** (was "3.5.x or latest"). Re-evaluate JDK 25 LTS later |
| ADR-003 | PostgreSQL is sole source of truth; Redis non-authoritative | Prompt §4 | Redis outage must degrade to DB reads |
| ADR-004 | Shared schema multi-tenancy + `store_id` + RLS | Cheapest path to future multi-shop without a rewrite | Re-evaluate schema-per-tenant only at large scale |
| ADR-005 | Money as NUMERIC(14,2)/BigDecimal HALF_UP; qty in base units NUMERIC(14,3) | Financial correctness | CA to confirm GST rounding convention (per line vs per invoice) |
| ADR-006 | Append-only ledger/audit enforced by triggers + grants + hash chain | Tamper resistance | Off-box shipping of audit head hash daily |
| ADR-007 | Manual payment verification; `PaymentProvider` port | No verified bank/UPI API; screenshots are not proof | Gateway adapter later; webhook-verified |
| ADR-008 | pgvector behind `VectorSearchService` | Prompt §7; avoid extra infra | Migrate only if p95 search > 1 s at agreed load |
| ADR-009 | LLM is advisory; deterministic resolver + backend validation | Prevents price/stock/payment manipulation | LLM provider swappable; no tools with side effects |
| ADR-010 | Admin auth: opaque server-side sessions (HttpOnly/Secure/SameSite=Strict cookie) + CSRF + TOTP MFA (+ recovery codes) | Revocation + XSS resilience over JWT. **Implemented in Phase 1 with the DB (`admin_sessions`) as the authoritative store, not Redis**: only SHA-256 of the token is stored, cookie = `<storeId>.<256-bit secret>` so tenant context is bound before lookup | WebAuthn deferred. Redis may cache later; never authoritative |
| ADR-011 | Argon2id via Spring Security `Argon2PasswordEncoder` (BouncyCastle) | Spec requirement | Tune memory/iterations on prod hardware |
| ADR-012 | Field-level AES-GCM envelope encryption; HMAC blind index for phone | PII minimisation, searchable without plaintext | KEK from env now; KMS when cloud account exists |
| ADR-013 | WhatsApp provider behind `MessagingGateway` port; Meta Cloud API only | Keeps domain clean | – |
| ADR-014 | Docker-only for Postgres/Redis in dev | No host installs | Requires Docker Desktop |
| ADR-015 | `stores` table is not RLS-protected (SELECT-only for app) | Tenant must be resolvable before a context exists (login); holds no sensitive data | Revisit for multi-shop onboarding |
| ADR-016 | Store context bound per transaction by a custom `JpaTransactionManager` (`set_config(..., true)`) | Cannot be forgotten by developers; no leakage across pooled connections; fail-closed when unset | ArchUnit restricts who may set the context (identity/store only) |
| ADR-017 | Hash chain computed by DB trigger; app has INSERT/SELECT only on `audit_logs`/`security_events` | App cannot forge/alter history | DB owner/superuser can still disable triggers: anchor the chain head off-box in Phase 10 |
| ADR-018 | Account lockout = sliding failure window on `login_attempts` (5 failures/15 min per email hash) + per-IP Redis limit | Works for unknown accounts, no enumeration, auto-recovers | Attacker can delay a victim's login for 15 min (accepted; IP limit + MFA mitigate) |
| ADR-019 | Role->permission matrix lives in a migration (V005), MFA requirement in `roles.mfa_required` | Authorization changes are reviewed and versioned; app cannot self-grant | Add new permissions via new migrations |
| ADR-020 | Flyway uses the migrator role from the same app process in dev/test | Simplicity for Phase 1 | **Production should run migrations as a separate step so the runtime process never holds migrator credentials** (Phase 10) |

---

## ADR-021: MANAGER requires MFA (Phase 2)
Accepted. MANAGER can change prices and stock, so it joins OWNER and FINANCE_STAFF as an MFA-required role (V007). Staff roles without price/payment authority remain optional-MFA.

## ADR-022: Stock as base-unit ledger with conditional-update concurrency control
Accepted. Quantities are NUMERIC(14,3) in g/ml/piece. `inventory` holds on_hand/reserved; every change is a single conditional UPDATE (the WHERE clause is the invariant) plus an immutable `inventory_movements` row. CHECK constraints are a second line of defence. Reservations are rows with an expiry, resolved exactly once; a sweeper uses `FOR UPDATE SKIP LOCKED`. Rejected: application-level locks (do not survive multiple instances) and optimistic version retries (more complexity for the same guarantee).

---

## ADR-023: Order totals are computed once at checkout and frozen
Accepted. `PricingEngine` is pure and deterministic (HALF_UP per line, GST-inclusive shelf prices). The result is stored in immutable `order_items` and guarded `orders` columns. Later price changes never affect existing orders; refunds/corrections use compensating records (Phase 4).

## ADR-024: Payment confirmation is a system transition
Accepted. `PENDING_PAYMENT -> CONFIRMED` is exposed only as `OrderService.confirmPayment`, to be invoked by the Phase 4 payment-verification service after an authorised, MFA-stepped-up, audited staff action. No staff status endpoint can set it. Confirmation commits the reservations in the same transaction, so an expired reservation blocks confirmation instead of overselling.

---

## ADR-025: Double-entry ledger with deferred balance constraint
Accepted. Every money event (payment receipt, refund, expense, void) posts a journal keyed by (ref_type, ref_id, kind), so it can post once. Balance is checked in code and by a deferred constraint trigger at commit. Corrections are reversing journals. Sales are recorded net of included GST. Chosen over single-entry totals because reports, refunds and later COGS must reconcile to one source of truth.

## ADR-026: Payment claims extend the stock hold; verification is all-or-nothing
Accepted. A customer claim extends the order/reservation expiry by 4 hours (extend-only, enforced by trigger). Verification, order confirmation and ledger posting share one transaction, so a verification can never leave money recorded without the stock sale (or the reverse). Rejected alternative: confirm first and reconcile later (creates paid-but-unfulfillable orders).

## ADR-027: Refund self-approval exception for the owner
Accepted. The approver must differ from the requester, except an OWNER (single-owner shop) may approve their own request; this is flagged `self_approved` and audited as `REFUND_SELF_APPROVED`. Only the owner holds both order-management and refund-approval authority, so in practice other roles cannot reach self-approval.

---

## ADR-028: Weighted-average costing; cost frozen at verified sale
Accepted. Each product keeps a weighted-average cost per base unit, updated atomically in one SQL statement on every costed receipt. The cost of a sale is frozen when payment is verified (not at order creation, since unpaid orders may never sell) and posted to the ledger in the same transaction. Unknown cost is recorded as un-costed and surfaced in reports instead of being estimated. FIFO/batch costing was rejected for now (needs batch and expiry tracking; revisit with FSSAI expiry work).

## ADR-029: Reconciliation is an immutable manual comparison
Accepted. A reconciliation records ledger balance vs counted/statement balance with an explanation; it never edits history. Any adjustment is a separate over/short journal chosen explicitly by the user. Statement import and line matching are deferred.

---

## ADR-030: Webhook authenticated by signature; tenant is server-side
Accepted. `/webhooks/whatsapp` is open at the HTTP layer and CSRF-exempt, but every POST must carry a valid HMAC-SHA256 of the raw body. The tenant is resolved by `TenantRunner` (default store now; verified phone-number-id route table for multi-shop later), never from payload content. Only the `whatsapp` module may use `TenantRunner` (ArchUnit).

## ADR-031: One transaction per inbound message; refusals roll back whole
Accepted. The JPA dialect has no savepoints, so a refused request (a business rule) rolls back the entire attempt (cart, order, state) and a second small transaction stores the inbound message and the explanation. The WhatsApp message id is the idempotency key end to end, so Meta retries are safe.

## ADR-032: Orders announce by event; the chat module listens
Accepted. `OrderStatusChanged` is published inside the order transaction and consumed AFTER_COMMIT by `whatsapp.OrderNotifier`. `orders` never depends on `whatsapp` (ArchUnit). A failed notification can never fail an order.

## ADR-033: The chat module's own persistence is a service, not a repository
Accepted. `ConversationService` owns only the `whatsapp_*` tables. The rule "channel/AI code never uses repositories" is about domain data: the engine reaches customers, carts, orders and payments only through their services.

---

## ADR-034: Local n-gram embedder first; semantics via staff aliases
Accepted. A free, offline, deterministic hashing embedder gives typo/variant tolerance in every script with no third-party data flow or cost. True cross-language semantics are handled by curated aliases and a misses queue. A neural embedder can replace it behind `Embedder` after a measured need and approval.

## ADR-035: Advisory AI is structurally unable to act
Accepted. The advisor's output type is an intent enum plus a sanitised search phrase. The `ai` package depends on nothing of the shop (ArchUnit), input is redacted, output re-validated, failures ignored, and the suggestion is re-run through server search with customer confirmation. Default is no advisor.

---

## ADR-036: Discounts are decided before an order is frozen, through a port
Accepted. A discount lowers the order's goods total (`subtotal`) at checkout, and is recorded separately (`discount_total`, `line_discount`) so the list price stays derivable. Everything downstream (GST, ledger posting, COGS, margins, payment amount) therefore works unchanged on the real sale, and no after-the-fact adjustment entries are needed. The order module calls a `DiscountPolicy` port; the `promotion` module implements it and reacts to order status events inside the same transaction (BEFORE_COMMIT), so an order change and its coupon/points effect commit or fail together. Rejected alternative: keep full-price subtotal and post a separate discount expense at payment (more ledger lines, and every report would have to net it).

## ADR-037: Loyalty points are earned on delivery, spent at checkout
Accepted. Spending at checkout (and restoring on cancel/expiry) prevents the same points funding two open orders; earning only when goods are handed over avoids rewarding orders that are later cancelled. A database CHECK and a unique-per-order ledger index are the final guard, not application code alone.

---

## ADR-038: Dashboard is a same-origin SPA with cookie sessions, no token storage
Accepted. The backend already issues an HttpOnly, SameSite=Strict session cookie and a double-submit CSRF cookie, so the SPA stores nothing and runs on the same origin as `/api` (Vite proxy in dev, Nginx in production). CORS stays off. Rejected: bearer tokens in localStorage (readable by any injected script) and a separate dashboard domain (breaks SameSite=Strict, needs CORS). The CSRF cookie is the only source of the token because the server rotates it after authentication changes.

## ADR-039: UI gating is cosmetic; server refusals drive behaviour
Accepted. Hiding buttons by permission improves usability, but the UI never infers authority: every action is sent and the server's answer is shown. A refused sensitive action triggers a fresh-MFA prompt and one retry, because the server's 403 for a stale MFA step-up is deliberately indistinguishable from a missing permission.

---

## ADR-040: Tap ids are references, never values
Accepted. Buttons and list rows carry only an id (`p:<product>`, `q:<product>:<index>`, `f:<step>`). The server rebuilds what that id may mean (the quantity options for that product type, the product's current price) and refuses anything unknown by showing the menu. A webhook body is signed by Meta but the tap text originates from a customer's phone, so it is treated as untrusted input like typed text.

## ADR-041: Delivery distance is measured by the server from a pin; the fee is recomputed at checkout
Accepted. The chat only stores the customer's coordinates. `DeliveryPolicy` (free km, per started km, radius, all configuration) turns them into a fee, and `OrderService.checkout` recomputes it from the stored pin so that an earlier quote can never be replayed at a different price. Straight-line distance is used (no external routing service, no extra data sharing); the shop accepts the small under-charge on winding routes for the trial.

---

## ADR-042: SMS one-time code replaces the authenticator app as the staff second factor (when enabled)
Accepted at the owner's request (staff-only dashboard, lower setup burden, no authenticator app). Password stays the first factor; SMS alone never signs anyone in. SMS is a single method while enabled: no authenticator or recovery-code fallback, so a stolen password plus a second weaker channel cannot be combined. The code is generated locally and sent through MSG91's Send OTP with our own value, so verification never depends on the provider's state and only a keyed hash is stored. The provider sits behind the `SmsSender` port with one real adapter and a fake for tests. Cost and abuse are bounded by a resend cooldown, per-user hourly and per-shop daily caps. Trade-offs accepted: SIM-swap exposure, and an outage at the provider blocks sign-in.

