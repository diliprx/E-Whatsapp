# Requirements Traceability Matrix

Maps each section of the master prompt to module(s), phase and verification. `Status` is honest and reflects evidence as of the end of Phase 1 (2026-12-29).

| Req § | Requirement | Module(s) | Phase | Verification (test classes) | Status |
|---|---|---|---|---|---|
| 1 | Single store now, multi-tenant-ready (`store_id`, no cross-store access) | store, identity, common | 1 | `TenantIsolationIT` (7), `UserAdminIT.cannotReachAnotherStoresUserById`, `MigrationIT.everyTableWithStoreIdHasForcedRlsAndAPolicy` | **Phase 1 done** for identity/security tables; the generic RLS test guards every future business table |
| 2 | WhatsApp customer journey, human handover, fallback | whatsapp, cart, order, payment | 3,5 | planned `CustomerJourneyIT` | Not started |
| 3 | Five languages, translation abstraction | localization | 2,5 | planned | Not started |
| 4 | Stack (Java 21, Spring Boot, PG+pgvector, Redis, Docker) | all | 1,8,10 | `mvnw verify` BUILD SUCCESS; compose stack healthy; `MigrationIT.seedDataAndExtensionsPresent` (vector works); app booted against compose | **Backend/infra done**; React dashboard Phase 8; Nginx/TLS Phase 10 |
| 5 | WhatsApp Cloud API, signatures, idempotency | whatsapp | 5 | planned | Not started |
| 6 | Catalogue, units, reservations, immutable movements | catalogue, inventory | 2 | planned; ArchUnit forbids float/double entity fields | Not started |
| 7 | pgvector hybrid search, AI separation | search, ai | 6 | ArchUnit rules already bind future `ai`/`whatsapp`/`search` packages (`domain_does_not_depend_on_whatsapp_or_ai`, `whatsapp_and_ai_never_touch_repositories_directly`) | Rules only; no AI code |
| 8 | Server-side cart & checkout | cart, order | 3 | planned | Not started |
| 9 | Manual UPI payment; only authorised staff verify | payment, reconciliation | 4 | **Foundations**: `MigrationIT.paymentVerificationAndRefundPermissionsAreTightlyHeld`, `RbacMatrixIT.paymentVerificationNeedsFreshMfaStepUp` (test-only probe endpoint) | Authorisation model + MFA step-up done; **payment module not started** |
| 10 | Sales, expenses, ledger, reports | finance, expense, analytics | 4 | planned | Not started |
| 11 | Coupons, loyalty | coupon, loyalty | 7 | partial | Coupons, points, consent done and tested; campaign sending not done |
| 12 | Delivery & pickup | fulfilment, delivery | 3,8 | planned (`DELIVERY_*_ASSIGNED` permissions seeded) | Not started |
| 13 | DB schema | db/migration | 1–7 | `MigrationIT` (8): validate, roles, grants, RLS, no floats, seed | **Phase 1 subset done**: stores, roles, permissions, role_permissions, users, user_roles, user_mfa, user_recovery_codes, admin_sessions, login_attempts, audit_logs, security_events (V001–V006). Remaining tables in later phases |
| 14 | Security controls | security, identity, audit | 1–9 | `AuthFlowIT` (13), `RbacMatrixIT` (5), `UserAdminIT` (8), `EdgeSecurityIT` (9), `RateLimitIT`, `AuditChainIT` (6), `FieldCipherTest`, `TotpServiceTest`, `PasswordPolicyTest`, `BootstrapOwnerIT` | **Phase 1 subset done** (authn, MFA, RBAC, sessions, CSRF, headers, CORS, rate limit, audit chain, field encryption, actuator lockdown). Webhook, upload, export controls: later phases |
| 15 | Indian law register | compliance | 0,9 | `docs/COMPLIANCE_REGISTER.md` | Draft; no row evidenced |
| 16 | Admin dashboard | admin-dashboard | 8 | planned | Not started |
| 17 | Scalability targets | all | 10 | planned (k6) | Not started |
| 18 | Testing | tests | all | 80 automated tests (22 unit/arch + 58 IT) | In progress |
| 19 | DevSecOps | infrastructure | 1,9,10 | gitleaks (staged content: no leaks), Trivy fs (0 HIGH/CRITICAL dependency vulns); CI workflow written but **never executed** | Partial: no SBOM, SAST, DAST, image scan yet |
| 20 | Project structure | repo | 1 | repo layout | Backend/infra/docs present; admin-dashboard etc. later |
| 21–22 | Phased execution & reporting | docs | all | `IMPLEMENTATION_STATUS.md` | Phase 1 reported |
| 23 | Definition of done | – | 10 | checklist | Not started |

## Phase 1 test inventory (80 tests, all passing on 2026-12-29)

| Class | Tests | Proves |
|---|---|---|
| `ArchitectureTest` | 10 | no module cycles; domain does not depend on whatsapp/ai; whatsapp/ai never touch repositories; controllers never touch repositories; only `store`/`identity` may bind tenant context; no field injection; no float/double entity fields; no System.out, java.util.logging or generic exceptions |
| `FieldCipherTest` | 5 | AES-GCM round-trip, random nonce, AAD binding, tamper and wrong-key rejection, bad keys refused |
| `TotpServiceTest` | 4 | RFC 6238 vectors, +/-1 step window, replay rejection, malformed input |
| `PasswordPolicyTest` | 3 | length/common/email-derived rejection; messages never echo the password |
| `MigrationIT` | 8 | Flyway validate (6 applied); app and migrator are not superuser/BYPASSRLS; app owns nothing and cannot CREATE; every `store_id` table has FORCE RLS + policy; append-only and reference tables immutable for the app role; no float columns; seed data and pgvector; `PAYMENT_VERIFY` held only by OWNER and FINANCE_STAFF, `REFUND_APPROVE` only by OWNER, MFA-required roles = OWNER and FINANCE_STAFF |
| `TenantIsolationIT` | 7 | store sees only own rows; no context means no rows; cross-store read/update by id blocked; cross-store insert blocked; context is transaction-local (no pool leakage); 8 concurrent threads keep their own context; app role cannot disable RLS or alter schema |
| `AuditChainIT` | 6 | contiguous chain verifies; app cannot UPDATE/DELETE/TRUNCATE; privileged tampering detected; 80 concurrent writes give an unbroken chain; secrets redacted; app cannot forge sequence or hash |
| `AuthFlowIT` | 13 | CSRF enforced; no account enumeration; cookie flags; OWNER/FINANCE must enrol MFA before any API use; session rotation; TOTP single-use; MFA lockout; recovery codes single-use and security-logged; throttling and automatic recovery; forced password change; idle/absolute timeouts; forged cookies; no secrets in audit/log tables; Argon2id hashes only |
| `RbacMatrixIT` | 5 | 7 roles x 5 endpoints; anonymous and unknown routes denied; payment-verify needs fresh MFA step-up; denials recorded as security events; MANAGER cannot mint an OWNER |
| `UserAdminIT` | 8 | create staff (forced password change, audited, no password echo); weak password / unknown role / mass assignment rejected; cross-store ids give 404; no self-escalation or lockout; role change and disable kill sessions; MFA reset forces re-enrolment; mutations need fresh MFA; pagination capped |
| `EdgeSecurityIT` | 9 | actuator closed except health probes; no default in-memory user; API docs off by default; security headers; no stack traces or echoed secrets; 413 on oversize; CORS closed by default |
| `RateLimitIT` | 1 | per-IP throttle through real Redis |
| `BootstrapOwnerIT` | 1 | one OWNER bootstrapped, must change password and still enrol MFA, audited without secrets |

---

## Phase 2 additions (2026-12-29)

| Requirement | Implementation | Evidence |
|---|---|---|
| Catalogue with units kg/g/L/ml/piece/pack/bundle, canonical base-unit stock | `Unit`, `UnitType`, `Quantity`, V008/V009 | `QuantityTest`, `InventoryIT.stockInKilogramsIsStoredAsGrams` |
| 5 languages + English/Tanglish names and aliases | `product_translations`, `product_aliases`, `TextNormalizer` | `CatalogueIT.aliasesAndTranslationsInFiveLanguagesAreSearchable` |
| Staff-only price authority; AI cannot set prices | `PRICE_UPDATE` + MFA step-up, history + audit | `CatalogueIT.priceChangeIsRecordedInHistoryAndAudit`, `rolesWithoutPermissionAreRefused` |
| Price fat-finger guard, daily sheet atomic | `CatalogueService.applyPrice/updateDailyPrices` | `moreThanFiftyPercentNeedsConfirmation`, `dailySheetIsAllOrNothing` |
| GST/HSN fields, no hardcoded tax assumption | `tax_class` UNCONFIGURED default, CHECK + service rules | `CatalogueIT.gstRulesAreEnforced` |
| No overselling | conditional UPDATE + CHECK(reserved <= on_hand) | `twoBuyersForTheLastUnitExactlyOneWins`, `heavyContentionNeverOversells` |
| Reservations expire and release stock | `ReservationService.expireDue`, `ReservationExpiryJob` | `releaseCommitAndExpiryResolveExactlyOnce`, `concurrentCommitAndExpirySweepNeverDoubleReleases` |
| Immutable inventory/price ledgers, compensating corrections | append-only triggers + grants | `movementLedgerAndCheckConstraintsAreEnforcedByTheDatabase` |
| Tenant isolation on new tables | FORCE RLS in V008/V009 | `MigrationIT` RLS guard, `CatalogueIT.catalogueIsTenantIsolated` |
| MFA for MANAGER | V007 | `MigrationIT`, `RbacMatrixIT` |
| Supplier PII encrypted | `SupplierService` + `FieldCipher` | **no dedicated test yet** (gap) |
| Supplier purchases / COGS capture | - | **Not implemented** (Phase 5) |

---

## Phase 3 additions (2026-12-29)

| Requirement | Implementation | Evidence |
|---|---|---|
| Server-side cart, no client prices | `CartService`, `cart_items` has no price column | `OrderFlowIT.cartRejectsWrongUnitsAndTooManyLines` |
| Deterministic pricing, golden tests | `PricingEngine` | `PricingEngineTest` (8) |
| Checkout snapshot immutable | `order_items`, `orders_guard` | `checkoutFreezesPricesAndReservesStock`, `databaseRefusesTamperingWithFrozenOrderData` |
| No overselling at checkout | reservation per line, all-or-nothing | `lastItemsGoToExactlyTheBuyersWhoCanGetThem`, `insufficientStockRollsBackEverything...` |
| Idempotent checkout | unique `(store, idempotency_key)` | `checkoutIsIdempotent` |
| Order state machine, exactly-once effects | `OrderStatus`, CAS updates | `confirmAndCancelRaceHasExactlyOneWinner...`, `deliveryLifecycleWithRoleBoundaries`, `pickupCompletesAndCannotBeDelivered` |
| Unpaid orders expire, stock released | `OrderService.expireDue`, `OrderExpiryJob` | `unpaidOrdersExpireAndFreeTheirStock` |
| Staff cannot confirm without payment | `CONFIRMED` only via `confirmPayment` | `deliveryLifecycleWithRoleBoundaries` |
| Delivery zones/fees staff-controlled | `DeliveryZoneService` (PRICE_UPDATE + MFA) | `deliveryFeeZoneAndAddressOwnership`, `freeDeliveryAboveThresholdAndMinimumOrder` |
| Delivery staff see only own deliveries | `deliveries/*` endpoints | `deliveryLifecycleWithRoleBoundaries` |
| Customer PII encrypted/minimised (DPDP) | `CustomerService`, AES-GCM + HMAC lookup | `customerPiiEncryptedMaskedAndNormalised` |
| Invoices, partial refunds, campaign sending | - | **Not implemented** |
| Customer erasure/export | - | **Not implemented** |

---

## Phase 4 additions (2026-12-29)

| Requirement | Implementation | Evidence |
|---|---|---|
| Screenshot / user UTR is not proof | claim vs verify split | `customerClaimNeverPaysAnOrderAnd...`, `onlyOwnerAndFinanceCanVerify...` |
| Payment verification separately authorised, audited | `PAYMENT_VERIFY` + MFA step-up, audit `PAYMENT_VERIFIED` | `verificationConfirmsOrderSellsStock...`, `RbacMatrixIT.paymentVerificationNeedsFreshMfaStepUp` |
| No order becomes paid without verification | ArchUnit `only_payment_module_confirms_orders`; no staff status path | `ArchitectureTest`, `OrderFlowIT.deliveryLifecycleWithRoleBoundaries` |
| Exact amount, no float | `numeric(14,2)`, BigDecimal compare | `amountMustMatchExactlyAndNothingChangesOnMismatch` |
| One bank credit = one payment | partial unique index | `oneBankCreditCannotVerifyTwoOrders` |
| Atomic verify + confirm + ledger | single transaction | `verificationOfACancelledOrderIsRefusedAndRollsBackCompletely`, `tenConcurrentVerifiers...` |
| Double-entry ledger balances | deferred constraint trigger + service check | `databaseRefusesTamperingWithPaymentsRefundsAndTheLedger`, `ledgerReportBalances...` |
| Financial records immutable, corrected by compensating entries | append-only grants/triggers, reversing journals | same; `expensesPostToTheLedgerAndAreCorrectedOnlyByVoid` |
| Refund: request/approve/pay by different authorities | `RefundService` | `refundNeedsRequestApprovalAndPayoutByDifferentAuthorities` |
| Expenses recorded and corrected with audit | `ExpenseService` | `expensesPostToTheLedger...` |
| Purchases, COGS, reconciliation, daily profit reports | - | **Not implemented** |

---

## Phase 4b additions (2026-12-29)

| Requirement | Implementation | Evidence |
|---|---|---|
| Purchases update stock and cost | `PurchaseService`, `InventoryRepository.receiveCosted` | `purchaseIncreasesStockPostsToLedgerAndAveragesCost`, `concurrentReceiptsAverageCorrectly` |
| Spending money needs more than stock rights | `SUPPLIER_MANAGE` + `INVENTORY_ADJUST`; void needs `EXPENSE_CORRECT` + MFA | `onlyAuthorisedRolesCanRecordAndVoidPurchases` |
| COGS frozen at sale | `CogsService`, `order_item_costs` | `verifiedSaleFreezesCostOfGoodsSold...` |
| Never guess unknown cost | un-costed flag + report warning | `standardCostIsUsedWhenThereIsNoPurchase...` |
| COGS reversed on refund | `RefundService` | `refundOfACancelledPaidOrderReversesTheCostOfSale` |
| Write-offs at cost | `InventoryService.adjust` | `writeOffsOfCostedStockHitTheLedger...` |
| Profit and stock-value reports | `ProfitReportController` | `profitReportIsConsistent...`, `inventoryValuationListsCostedStock...` |
| Cash/bank reconciliation | `ReconciliationService` | `reconciliationMatchesVariesAndOptionallyAdjusts`, `shortageIsBookedAsAnExpense...` |
| Immutable purchase/cost/reconciliation records | append-only grants + triggers | `databaseRefusesTamperingWithPurchasesCostsAndReconciliations` |
| Bank statement import / line matching, supplier credit, GST input credit | - | **Not implemented** |

---

## Phase 5 additions (2026-12-29)

| Requirement | Implementation | Evidence |
|---|---|---|
| Webhook authenticity (never trust webhooks) | HMAC-SHA256 on raw body, constant time | `unsignedOrBadlySignedPayloadsAreRejectedAndStoreNothing`, `handshakeChecksTheVerifyTokenAndNeverReflectsArbitraryInput` |
| Replay / duplicate protection | unique (store, wamid) + idempotent checkout key | `aRedeliveredWebhookIsProcessedOnlyOnce` |
| Chat can never confirm payment | claim only; staff `PAYMENT_VERIFY` + MFA | `customerCanBrowseOrderAndSubmitAPaymentClaimButOnlyStaffCanConfirmIt`, `imagesAreNotAcceptedAsProofOfPayment` |
| No AI authority over price/stock/payment | engine has no AI; prices from server pricing | engine design + above tests |
| PII encrypted at rest | per-row AES-GCM message bodies | `messageTextIsEncryptedAtRest` |
| Reliable outbound messaging | outbox with lease/backoff | `outboxSendsOnceAndRetries...`, `permanentRejectionsFail...` |
| WhatsApp 24 h session rule | outbox + staff reply refuse | `freeFormMessagesAreNotSent...`, `staffCannotReplyAfterTheWindow...` |
| Human handover | takeover/reply/release, audited | `staffCanTakeOverReplyAndHandBackToTheBot` |
| Abuse limits | 3 unpaid orders, 30 msg/min | `thereIsACapOnUnpaidOrders...`, `aFloodFromOneCustomerIsThrottled` |
| Consent withdrawal | STOP | `stopWithdrawsMarketingConsentAndIsAudited` |
| Native-language messages (5 languages) | **mechanism only; English text only** | `languageSwitchWorksAndFallsBack...` |
| Templates, buttons, media, AI understanding | - | **Not implemented** |

---

## Phase 6 additions (2026-12-29)

| Requirement | Implementation | Evidence |
|---|---|---|
| pgvector hybrid search | `SearchService` text + vector + RRF | `newProductsAreIndexedAutomatically...`, `aliasesAndTranslationsAreSearchable...` |
| Index consistency | BEFORE_COMMIT listener, reindex endpoint | `renamingAProductUpdatesTheIndex`, `reindexRebuildsEverything...` |
| Inactive products hidden | active filter in both legs | `inactiveProductsNeverAppear` |
| AI advisory only | `Suggestion` has no money/stock fields; guard; ArchUnit isolation | `AdvisorGuardTest`, `AdvisorIT`, `ai_module_is_isolated_from_business_modules` |
| AI cannot set price/stock/payment | server pricing; suggestions re-searched and confirmed | `theAdvisorCanPointTheSearchAtARealProduct...`, `aHostileOrBrokenAdvisorAchievesNothing` |
| Data minimisation to AI | `Redactor` | `personalDataIsRemovedBeforeTheAdvisorSeesIt` |
| Fuzzy never auto-adds | confirm step | `aMisspeltItemInChatGetsSuggestions...` |
| Vernacular coverage | aliases + miss list | `missesAreCountedWithoutPersonalData...` (semantic model **not** built) |
| LLM integration, accuracy evaluation | - | **Not implemented** |

## Phase 7 additions (2026-12-29)

| Requirement | Implementation | Evidence |
|---|---|---|
| Server-side discount maths | `PricingEngine` allocation + `PromotionService` | `DiscountPricingTest`, `percentCouponWithCapDiscounts...` |
| Books see the discounted sale | order subtotal is net of discount | `theBooksSeeTheDiscountedSaleNotTheListPrice` |
| Coupon limits cannot be exceeded | row lock at checkout | `aSingleUseCouponCannotBeWonTwiceByConcurrentCheckouts`, `perCustomerAndTotalLimitsAreEnforced` |
| Coupon terms immutable | `coupons_guard` trigger | `percentAboveNinetyAndBadTerms...` |
| Points cannot be overspent or double-earned | CHECK balance >= 0, unique ledger index, append-only | `pointsAreSpentRestoredAndEarned...`, `pointsAreEarnedOnlyOnce...` |
| Staff points adjustment controlled | `COUPON_MANAGE` + fresh MFA + reason + audit | `adjustmentsNeedAReason...`, `couponAdminIsLimited...` |
| Marketing consent explicit, withdrawable, audited | `SUBSCRIBE` / `STOP`, audit log | `marketingConsentIsGivenOnlyByTheCustomer...` |
| Promotions isolated from stock/money/chat | ArchUnit | `orders_depend_on_promotions_only_through_the_port`, `promotions_never_touch_stock_money_or_chat` |

## Phase 8 additions (2026-12-29, first slice)

| Requirement | Implementation | Evidence |
|---|---|---|
| Private admin dashboard, no customer website | `dashboard/` SPA, staff sign-in only | `LoginPage.test.tsx`, manual browser run |
| MFA enrolment/verify in UI | `LoginPage` | `LoginPage.test.tsx` (5), real-backend run |
| CSRF correct across auth changes | `api/client.ts` cookie-only token | `never reuses an old token...` + real-backend bug found and fixed |
| Payment verification separate, MFA-gated, not proof | `PaymentsPage`, `sensitive` retry | `PaymentsPage` tests (3) |
| Staff UI cannot confirm unpaid orders | no confirm action on order screen | `does not let an unpaid order be confirmed...` |
| Customer text cannot inject HTML | plain-text rendering | `renders customer messages as plain text...` |
| Fat-finger price guard honoured | confirm checkbox on `LARGE_PRICE_CHANGE` | `asks for explicit confirmation...` + real-backend run |
| Stock adjustments idempotent | key per dialog | `...one idempotency key per adjustment dialog` |
| Role-appropriate menu | `Layout` permission filter | `shows only the sections a role may use` |

## Phase 8b additions (2026-12-29)

| Requirement | Implementation | Evidence |
|---|---|---|
| Customers order only through WhatsApp, by tapping | `ConversationEngine` tap flow, `Interactive` | `WhatsAppTapIT.aCustomerCanOrderWithoutTypingAnything`, paging test |
| Taps cannot be forged into prices/amounts | quantity ids index a server-built list; ids re-validated | `forgedOrStaleTapsChangeNothing...` |
| Delivery: free to 3 km then Rs 10/km, max radius | `DeliveryPolicy`, `OrderService.checkout` | `DeliveryPolicyTest`, `deliveryWithinThreeKm...`, `deliveryBeyondThreeKm...`, `aPinBeyondTheRadius...` |
| Customer location is private | encrypted pin and address; distance frozen on order; V016 | `deliveryWithinThreeKm...` (ciphertext checks) |
| WhatsApp message limits respected | `Interactive` clipping and caps | `InteractiveTest` (4) |

## Phase 8c additions (2026-12-29)

| Requirement | Implementation | Evidence |
|---|---|---|
| Staff sign in with an SMS code on every login | `AuthService`, `SmsOtpService`, `/auth/otp/send` | `StaffSmsOtpIT.everyLoginNeedsAFreshCode...` |
| Codes: single-use, expiring, guess-limited, hashed | `SmsOtpService`, `sms_otps` (V017) | `aCodeWorksOnceOnly...`, `wrongOrExpired...`, `tooManyWrongGuesses...`, `codesAndPhonesAreNotStoredInTheClear` |
| SMS cost/abuse control | cooldown, per-user hourly and per-shop daily caps | `resendWithinTheCooldown...`, `sendingIsCappedPerUserPerHour` |
| Phone is private; only the registered number is texted | encrypted `phone_enc`, masked hint, no destination in request | `everyLoginNeeds...`, `Msg91SmsSenderTest` |
| Changing a phone is controlled and audited | `PUT /admin/users/{id}/phone`: USER_MANAGE + fresh code, sessions revoked | `stepUpUsesANewSmsCode...` |
| Provider failures handled honestly | MSG91 body checked, generic error, no usable code | `aProviderFailure...`, `aSuccessStatusWithAnErrorBodyIsAFailure` |
| Account without a phone cannot sign in | `PHONE_REQUIRED` | `anAccountWithoutAPhone...` |

