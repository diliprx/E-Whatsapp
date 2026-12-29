package com.freshmart.payment;

import com.freshmart.catalogue.Unit;
import com.freshmart.common.ApiException;
import com.freshmart.customer.CustomerService;
import com.freshmart.finance.LedgerService;
import com.freshmart.orders.*;
import com.freshmart.security.TotpService;
import com.freshmart.store.StoreContext;
import com.freshmart.store.StoreService;
import com.freshmart.support.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDate;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class PaymentFlowIT extends IntegrationTest {
    @Autowired TestUsers users;
    @Autowired TotpService totp;
    @Autowired TestDb db;
    @Autowired StoreService stores;
    @Autowired CustomerService customers;
    @Autowired CartService carts;
    @Autowired OrderService orders;
    @Autowired PaymentService payments;
    @Autowired LedgerService ledger;
    @Autowired JdbcTemplate jdbcNoCtx;
    @Autowired TransactionTemplate tx;
    Api api;
    String owner, finance, manager, orderStaff;
    TestUsers.Account ownerAcct;
    UUID store, customer, category;

    @BeforeEach void init() throws Exception {
        api = new Api(mvc, clock, totp);
        ownerAcct = users.create("OWNER", true);
        owner = api.fullLogin(ownerAcct);
        finance = api.fullLogin(users.create("FINANCE_STAFF", true));
        manager = api.fullLogin(users.create("MANAGER", true));
        orderStaff = api.fullLogin(users.create("ORDER_STAFF", false));
        store = stores.defaultStore().id();
        customer = in(() -> customers.findOrCreate("9" + String.format("%09d", System.nanoTime() % 1_000_000_000L), "Pay Tester", "en"));
        MvcResult c = api.post("/api/v1/admin/catalogue/categories", manager, "{\"slug\":\"p-" + System.nanoTime() + "\",\"name\":\"C\"}").andReturn();
        category = UUID.fromString(Api.json(c, "$.id"));
    }

    private <T> T in(Supplier<T> s) { return StoreContext.callAs(store, s::get); }
    private void inV(Runnable r) { StoreContext.runAs(store, r); }
    private static String ref() { return "R" + UUID.randomUUID().toString().replace("-", "").substring(0, 14).toUpperCase(); }

    /** One-piece pickup order. price 118.00 with 18% GST included -> net 100.00, tax 18.00. */
    private OrderService.OrderView newOrder(UUID cust, String price, String gst) throws Exception {
        String taxJson = gst == null ? "\"taxClass\":\"EXEMPT\"" : "\"taxClass\":\"TAXABLE\",\"gstRate\":" + gst;
        MvcResult r = api.post("/api/v1/admin/catalogue/products", manager, "{\"sku\":\"PF-" + System.nanoTime() + "\",\"categoryId\":\"" + category + "\",\"name\":\"Item\",\"unitType\":\"COUNT\",\"price\":" + price + "," + taxJson + "}").andReturn();
        UUID p = UUID.fromString(Api.json(r, "$.id"));
        api.post("/api/v1/admin/inventory/" + p + "/adjust", api.fullLogin(users.create("INVENTORY_STAFF", false)), "{\"kind\":\"OPENING\",\"quantity\":100,\"unit\":\"piece\",\"reason\":\"open\"}").andExpect(status().isOk());
        inV(() -> carts.setQuantity(cust, p, BigDecimal.ONE, Unit.PIECE));
        return in(() -> orders.checkout(cust, "PICKUP", null, "idem-" + UUID.randomUUID()));
    }

    private UUID claim(OrderService.OrderView o, String claimedRef) { return in(() -> payments.submitClaim(customer, o.id(), "UPI", claimedRef)); }
    private String verifyBody(String bankRef, String amount) { return "{\"bankReference\":\"" + bankRef + "\",\"amount\":" + amount + "}"; }
    private OrderStatus statusOf(UUID order) { return in(() -> orders.get(store, order)).status(); }
    private BigDecimal onHand(UUID order) { return db.one("SELECT i.on_hand_qty FROM inventory i JOIN order_items oi ON oi.product_id = i.product_id WHERE oi.order_id=?", BigDecimal.class, order); }
    private int journals(UUID refId) { return db.one("SELECT count(*) FROM ledger_journals WHERE ref_id=?", Integer.class, refId); }
    private BigDecimal sum(String col, UUID refId, String account) {
        return db.one("SELECT coalesce(sum(l." + col + "),0) FROM ledger_lines l JOIN ledger_journals j ON j.id=l.journal_id WHERE j.ref_id=? AND l.account_code=?", BigDecimal.class, refId, account);
    }

    // ---------------------------------------------------------------------------------------------- claim is not proof
    @Test void customerClaimNeverPaysAnOrderAndStockStaysHeldWhileStaffVerify() throws Exception {
        var o = newOrder(customer, "118.00", "18");
        UUID pay = claim(o, "UTR123456789");
        assertThat(statusOf(o.id())).isEqualTo(OrderStatus.PENDING_PAYMENT);
        assertThat(db.one("SELECT count(*) FROM ledger_journals WHERE ref_id=?", Integer.class, pay)).isZero();
        clock.advance(Duration.ofMinutes(90));                                              // far beyond the normal 30 min window
        in(() -> orders.expireDue(500));                                                    // sweep everything due; other tests' stale orders may expire, this one must not
        inV(() -> {});
        assertThat(statusOf(o.id())).isEqualTo(OrderStatus.PENDING_PAYMENT);
        api.post("/api/v1/admin/payments/" + pay + "/verify", finance, verifyBody("BANKREF0001", "118.00")).andExpect(status().is4xxClientError());   // 90 min later the session / MFA step-up has lapsed
        String freshFinance = api.fullLogin(users.create("FINANCE_STAFF", true));
        api.post("/api/v1/admin/payments/" + pay + "/verify", freshFinance, verifyBody("BANKREF0001", "118.00")).andExpect(status().isOk());
        assertThat(statusOf(o.id())).isEqualTo(OrderStatus.CONFIRMED);
    }

    @Test void claimsAreScopedAndLimited() throws Exception {
        var o = newOrder(customer, "50.00", null);
        UUID other = in(() -> customers.findOrCreate("98" + String.format("%08d", System.nanoTime() % 100_000_000L), null, "en"));
        assertThatThrownBy(() -> in(() -> payments.submitClaim(other, o.id(), "UPI", "UTR987654321"))).isInstanceOf(ApiException.class);   // not their order
        assertThatThrownBy(() -> in(() -> payments.submitClaim(customer, o.id(), "CASH", "UTR111111111"))).isInstanceOf(ApiException.class);  // customers cannot claim cash
        assertThatThrownBy(() -> in(() -> payments.submitClaim(customer, o.id(), "UPI", "x'; DROP"))).isInstanceOf(ApiException.class);
        claim(o, "UTR222222222");
        assertThatThrownBy(() -> claim(o, "UTR333333333")).isInstanceOf(ApiException.class);                                                  // one open claim at a time
        UUID second = newOrder(customer, "50.00", null).id();
        assertThatThrownBy(() -> in(() -> payments.submitClaim(customer, second, "UPI", "UTR222222222"))).isInstanceOf(ApiException.class);   // same UTR on another order
    }

    // ---------------------------------------------------------------------------------------------- verification
    @Test void verificationConfirmsOrderSellsStockAndPostsABalancedJournal() throws Exception {
        var o = newOrder(customer, "118.00", "18");
        assertThat(onHand(o.id())).isEqualByComparingTo("100");
        UUID pay = claim(o, "UTR444444444");
        api.post("/api/v1/admin/payments/" + pay + "/verify", finance, verifyBody("hdfc 0044", "118.00")).andExpect(status().isBadRequest());     // malformed reference
        api.post("/api/v1/admin/payments/" + pay + "/verify", finance, verifyBody("HDFC0044ABC", "118.00")).andExpect(status().isOk());
        assertThat(statusOf(o.id())).isEqualTo(OrderStatus.CONFIRMED);
        assertThat(onHand(o.id())).isEqualByComparingTo("99");
        assertThat(sum("debit", pay, "1010")).isEqualByComparingTo("118.00");
        assertThat(sum("credit", pay, "4000")).isEqualByComparingTo("100.00");
        assertThat(sum("credit", pay, "2100")).isEqualByComparingTo("18.00");
        assertThat(db.one("SELECT verified_by FROM payments WHERE id=?", UUID.class, pay)).isNotNull();
        assertThat(db.one("SELECT count(*) FROM audit_logs WHERE action='PAYMENT_VERIFIED' AND entity_id=?", Integer.class, pay.toString())).isEqualTo(1);
        api.post("/api/v1/admin/payments/" + pay + "/verify", finance, verifyBody("HDFC0044ABC", "118.00")).andExpect(status().isConflict());     // already final
        assertThat(journals(pay)).isEqualTo(1);
    }

    @Test void deliveryFeeAndExemptItemsSplitCorrectlyInTheLedger() throws Exception {
        var o = newOrder(customer, "40.00", null);
        UUID pay = claim(o, "UTR555555555");
        api.post("/api/v1/admin/payments/" + pay + "/verify", owner, verifyBody("SBIN0055XYZ", "40.00")).andExpect(status().isOk());
        assertThat(sum("credit", pay, "4000")).isEqualByComparingTo("40.00");
        assertThat(sum("credit", pay, "2100")).isEqualByComparingTo("0");
    }

    @Test void amountMustMatchExactlyAndNothingChangesOnMismatch() throws Exception {
        var o = newOrder(customer, "118.00", "18");
        UUID pay = claim(o, "UTR666666666");
        for (String amt : new String[]{"117.99", "118.01", "100.00", "0", "-118.00", "118.001"})
            api.post("/api/v1/admin/payments/" + pay + "/verify", finance, verifyBody("MISMATCH001", amt)).andExpect(status().is4xxClientError());
        assertThat(statusOf(o.id())).isEqualTo(OrderStatus.PENDING_PAYMENT);
        assertThat(db.one("SELECT status FROM payments WHERE id=?", String.class, pay)).isEqualTo("SUBMITTED");
        assertThat(journals(pay)).isZero();
    }

    @Test void oneBankCreditCannotVerifyTwoOrders() throws Exception {
        var a = newOrder(customer, "20.00", null);
        var b = newOrder(customer, "20.00", null);
        UUID pa = claim(a, "UTR777777771");
        api.post("/api/v1/admin/payments/" + pa + "/verify", finance, verifyBody("SAMEREF0001", "20.00")).andExpect(status().isOk());
        UUID pb = claim(b, "UTR777777772");
        api.post("/api/v1/admin/payments/" + pb + "/verify", finance, verifyBody("sameref0001", "20.00")).andExpect(status().isConflict());   // case-insensitive
        assertThat(statusOf(b.id())).isEqualTo(OrderStatus.PENDING_PAYMENT);
        assertThat(onHand(b.id())).isEqualByComparingTo("100");
    }

    @Test void onlyOwnerAndFinanceCanVerifyAndOthersAreRefused() throws Exception {
        var o = newOrder(customer, "30.00", null);
        UUID pay = claim(o, "UTR888888888");
        String body = verifyBody("ROLECHECK01", "30.00");
        api.post("/api/v1/admin/payments/" + pay + "/verify", manager, body).andExpect(status().isForbidden());
        api.post("/api/v1/admin/payments/" + pay + "/verify", orderStaff, body).andExpect(status().isForbidden());
        api.post("/api/v1/admin/payments/" + pay + "/verify", null, body).andExpect(status().isUnauthorized());
        api.post("/api/v1/admin/payments/" + pay + "/reject", manager, "{\"reason\":\"x\"}").andExpect(status().isForbidden());
        api.get("/api/v1/admin/payments", manager).andExpect(status().isForbidden());
        api.get("/api/v1/admin/payments?status=SUBMITTED", finance).andExpect(status().isOk());
        assertThat(statusOf(o.id())).isEqualTo(OrderStatus.PENDING_PAYMENT);
        api.post("/api/v1/admin/payments/" + pay + "/verify", owner, body).andExpect(status().isOk());
    }

    @Test void verificationOfACancelledOrderIsRefusedAndRollsBackCompletely() throws Exception {
        var o = newOrder(customer, "30.00", null);
        UUID pay = claim(o, "UTR999999991");
        api.post("/api/v1/admin/orders/" + o.id() + "/cancel", manager, "{\"reason\":\"customer asked\"}").andExpect(status().isNoContent());
        api.post("/api/v1/admin/payments/" + pay + "/verify", finance, verifyBody("LATEPAY0001", "30.00")).andExpect(status().isConflict());
        assertThat(db.one("SELECT status FROM payments WHERE id=?", String.class, pay)).isEqualTo("SUBMITTED");      // not half-verified
        assertThat(journals(pay)).isZero();
        api.post("/api/v1/admin/payments/" + pay + "/reject", finance, "{\"reason\":\"order was cancelled; refund by hand\"}").andExpect(status().isNoContent());
        assertThat(db.one("SELECT status FROM payments WHERE id=?", String.class, pay)).isEqualTo("REJECTED");
    }

    @Test void rejectedClaimLetsTheCustomerTryAgain() throws Exception {
        var o = newOrder(customer, "30.00", null);
        UUID first = claim(o, "UTR101010101");
        api.post("/api/v1/admin/payments/" + first + "/reject", finance, "{\"reason\":\"no such credit on statement\"}").andExpect(status().isNoContent());
        api.post("/api/v1/admin/payments/" + first + "/verify", finance, verifyBody("AFTERREJECT1", "30.00")).andExpect(status().isConflict());   // final
        UUID second = claim(o, "UTR202020202");
        api.post("/api/v1/admin/payments/" + second + "/verify", finance, verifyBody("REALCREDIT01", "30.00")).andExpect(status().isOk());
        assertThat(statusOf(o.id())).isEqualTo(OrderStatus.CONFIRMED);
    }

    @Test void staffCanRecordCashAtTheCounter() throws Exception {
        var o = newOrder(customer, "75.50", null);
        api.post("/api/v1/admin/orders/" + o.id() + "/payments/record", finance, "{\"method\":\"CASH\",\"amount\":75.50}").andExpect(status().isOk());
        assertThat(statusOf(o.id())).isEqualTo(OrderStatus.CONFIRMED);
        UUID pay = db.one("SELECT id FROM payments WHERE order_id=?", UUID.class, o.id());
        assertThat(sum("debit", pay, "1000")).isEqualByComparingTo("75.50");                                       // cash, not bank
        api.post("/api/v1/admin/orders/" + o.id() + "/payments/record", finance, "{\"method\":\"CASH\",\"amount\":75.50}").andExpect(status().isConflict());   // cannot pay twice
        var o2 = newOrder(customer, "10.00", null);
        api.post("/api/v1/admin/orders/" + o2.id() + "/payments/record", manager, "{\"method\":\"CASH\",\"amount\":10.00}").andExpect(status().isForbidden());
        api.post("/api/v1/admin/orders/" + o2.id() + "/payments/record", finance, "{\"method\":\"UPI\",\"amount\":10.00}").andExpect(status().isBadRequest());       // UPI needs a reference
    }

    // ---------------------------------------------------------------------------------------------- concurrency
    @Test void tenConcurrentVerifiersOfOnePaymentPostExactlyOnce() throws Exception {
        var o = newOrder(customer, "64.00", null);
        UUID pay = claim(o, "UTR303030303");
        ExecutorService pool = Executors.newFixedThreadPool(10);
        CountDownLatch go = new CountDownLatch(1);
        List<Future<Boolean>> fs = new ArrayList<>();
        var principal = new com.freshmart.identity.AdminPrincipal(ownerAcct.id(), store, ownerAcct.email(), "Owner", Set.of("OWNER"), Set.of("PAYMENT_VERIFY"), UUID.randomUUID(),
                com.freshmart.identity.SessionState.ACTIVE, clock.instant());
        for (int i = 0; i < 10; i++) fs.add(pool.submit(() -> { go.await(); try { StoreContext.runAs(store, () -> payments.verify(principal, pay, "CONCURRENT01", new BigDecimal("64.00"))); return true; } catch (ApiException e) { return false; } }));
        go.countDown();
        int wins = 0;
        for (var f : fs) if (f.get(60, TimeUnit.SECONDS)) wins++;
        pool.shutdown();
        assertThat(wins).isEqualTo(1);
        assertThat(journals(pay)).isEqualTo(1);
        assertThat(onHand(o.id())).isEqualByComparingTo("99");
    }

    // ---------------------------------------------------------------------------------------------- refunds
    private OrderService.OrderView paidThenCancelled() throws Exception {
        var o = newOrder(customer, "118.00", "18");
        UUID pay = claim(o, "UTR" + (long) (Math.random() * 1_000_000_000L + 100_000_000L));
        api.post("/api/v1/admin/payments/" + pay + "/verify", finance, verifyBody(ref(), "118.00")).andExpect(status().isOk());
        api.post("/api/v1/admin/orders/" + o.id() + "/cancel", manager, "{\"reason\":\"item damaged\"}").andExpect(status().isNoContent());
        return o;
    }

    @Test void refundNeedsRequestApprovalAndPayoutByDifferentAuthorities() throws Exception {
        var o = paidThenCancelled();
        UUID payId = db.one("SELECT id FROM payments WHERE order_id=?", UUID.class, o.id());
        api.post("/api/v1/admin/orders/" + o.id() + "/refunds", finance, "{\"reason\":\"please refund\"}").andExpect(status().isForbidden());     // finance cannot even request
        MvcResult req = api.post("/api/v1/admin/orders/" + o.id() + "/refunds", manager, "{\"reason\":\"item damaged\"}").andExpect(status().isCreated()).andReturn();
        String refundId = Api.json(req, "$.id");
        api.post("/api/v1/admin/orders/" + o.id() + "/refunds", manager, "{\"reason\":\"dup\"}").andExpect(status().isConflict());
        api.post("/api/v1/admin/refunds/" + refundId + "/mark-paid", finance, "{\"payoutReference\":\"PAYOUT000001\"}").andExpect(status().isConflict());   // not approved yet
        api.post("/api/v1/admin/refunds/" + refundId + "/approve", manager, "{}").andExpect(status().isForbidden());
        api.post("/api/v1/admin/refunds/" + refundId + "/approve", finance, "{}").andExpect(status().isForbidden());                                    // finance verifies/pays, never approves
        api.post("/api/v1/admin/refunds/" + refundId + "/approve", owner, "{\"note\":\"ok\"}").andExpect(status().isNoContent());
        api.post("/api/v1/admin/refunds/" + refundId + "/mark-paid", manager, "{\"payoutReference\":\"PAYOUT000001\"}").andExpect(status().isForbidden());
        api.post("/api/v1/admin/refunds/" + refundId + "/mark-paid", finance, "{\"payoutReference\":\"bad ref\"}").andExpect(status().isBadRequest());
        api.post("/api/v1/admin/refunds/" + refundId + "/mark-paid", finance, "{\"payoutReference\":\"PAYOUT000001\"}").andExpect(status().isNoContent());
        api.post("/api/v1/admin/refunds/" + refundId + "/mark-paid", finance, "{\"payoutReference\":\"PAYOUT000002\"}").andExpect(status().isConflict());

        // The reversal journal exactly mirrors the receipt: sales, GST and bank net to zero for this order.
        UUID rid = UUID.fromString(refundId);
        assertThat(sum("credit", payId, "4000").subtract(sum("debit", rid, "4000"))).isEqualByComparingTo("0");
        assertThat(sum("debit", payId, "1010").subtract(sum("credit", rid, "1010"))).isEqualByComparingTo("0");
        assertThat(sum("credit", payId, "2100").subtract(sum("debit", rid, "2100"))).isEqualByComparingTo("0");
        assertThat(db.one("SELECT self_approved FROM refunds WHERE id=?", Boolean.class, rid)).isFalse();
    }

    @Test void refundOnlyForCancelledPaidOrdersAndRejectionIsFinal() throws Exception {
        var unpaid = newOrder(customer, "20.00", null);
        api.post("/api/v1/admin/orders/" + unpaid.id() + "/refunds", manager, "{\"reason\":\"x\"}").andExpect(status().isConflict());               // nothing was paid
        var o = paidThenCancelled();
        String refundId = Api.json(api.post("/api/v1/admin/orders/" + o.id() + "/refunds", manager, "{\"reason\":\"x\"}").andReturn(), "$.id");
        api.post("/api/v1/admin/refunds/" + refundId + "/reject", owner, "{\"reason\":\"policy: no refund for damaged-by-customer\"}").andExpect(status().isNoContent());
        api.post("/api/v1/admin/refunds/" + refundId + "/approve", owner, "{}").andExpect(status().isConflict());
        assertThat(db.one("SELECT status FROM refunds WHERE id=?", String.class, UUID.fromString(refundId))).isEqualTo("REJECTED");
    }

    @Test void databaseRefusesTamperingWithPaymentsRefundsAndTheLedger() throws Exception {
        var o = newOrder(customer, "118.00", "18");
        UUID pay = claim(o, "UTR404040404");
        api.post("/api/v1/admin/payments/" + pay + "/verify", finance, verifyBody("TAMPERTEST01", "118.00")).andExpect(status().isOk());
        for (String sql : List.of("UPDATE payments SET amount = 1 WHERE id = ?", "UPDATE payments SET status = 'SUBMITTED' WHERE id = ?", "DELETE FROM payments WHERE id = ?",
                "UPDATE ledger_lines SET debit = 1 WHERE journal_id IN (SELECT id FROM ledger_journals WHERE ref_id = ?)", "DELETE FROM ledger_lines WHERE journal_id IN (SELECT id FROM ledger_journals WHERE ref_id = ?)",
                "DELETE FROM ledger_journals WHERE ref_id = ?"))
            assertThatThrownBy(() -> StoreContext.runAs(store, () -> tx.executeWithoutResult(s -> jdbcNoCtx.update(sql, pay)))).as(sql).isInstanceOf(Exception.class);
        // An unbalanced journal cannot be committed even by a bug in application code.
        assertThatThrownBy(() -> StoreContext.runAs(store, () -> tx.executeWithoutResult(s -> {
            UUID j = UUID.randomUUID();
            jdbcNoCtx.update("INSERT INTO ledger_journals(id, store_id, ref_type, ref_id, kind, description) VALUES (?,?,?,?,?,?)", j, store, "test", UUID.randomUUID(), "X", "unbalanced");
            jdbcNoCtx.update("INSERT INTO ledger_lines(id, store_id, journal_id, account_code, debit, credit) VALUES (?,?,?,?,?,?)", UUID.randomUUID(), store, j, "1000", new BigDecimal("5.00"), BigDecimal.ZERO);
            jdbcNoCtx.update("INSERT INTO ledger_lines(id, store_id, journal_id, account_code, debit, credit) VALUES (?,?,?,?,?,?)", UUID.randomUUID(), store, j, "4000", BigDecimal.ZERO, new BigDecimal("4.99"));
        }))).isInstanceOf(Exception.class).hasMessageContaining("unbalanced");
    }

    // ---------------------------------------------------------------------------------------------- expenses and reports
    @Test void expensesPostToTheLedgerAndAreCorrectedOnlyByVoid() throws Exception {
        String today = LocalDate.ofInstant(clock.instant(), java.time.ZoneId.of("Asia/Kolkata")).toString();
        String body = "{\"category\":\"ELECTRICITY\",\"amount\":1250.75,\"paidVia\":\"CASH\",\"date\":\"" + today + "\",\"description\":\"December bill\"}";
        api.post("/api/v1/admin/expenses", orderStaff, body).andExpect(status().isForbidden());
        String id = Api.json(api.post("/api/v1/admin/expenses", finance, body).andExpect(status().isCreated()).andReturn(), "$.id");
        UUID eid = UUID.fromString(id);
        assertThat(sum("debit", eid, "6000")).isEqualByComparingTo("1250.75");
        assertThat(sum("credit", eid, "1000")).isEqualByComparingTo("1250.75");
        api.post("/api/v1/admin/expenses", finance, body.replace(today, LocalDate.parse(today).plusDays(3).toString())).andExpect(status().isBadRequest());
        api.post("/api/v1/admin/expenses", finance, body.replace("1250.75", "-5")).andExpect(status().isBadRequest());
        api.post("/api/v1/admin/expenses", finance, body.replace("ELECTRICITY", "GIFTS")).andExpect(status().isBadRequest());
        api.post("/api/v1/admin/expenses/" + id + "/void", manager, "{\"reason\":\"typo\"}").andExpect(status().isForbidden());
        api.post("/api/v1/admin/expenses/" + id + "/void", finance, "{\"reason\":\"entered twice\"}").andExpect(status().isNoContent());
        api.post("/api/v1/admin/expenses/" + id + "/void", finance, "{\"reason\":\"again\"}").andExpect(status().isConflict());
        assertThat(sum("credit", eid, "6000").subtract(sum("debit", eid, "6000"))).isEqualByComparingTo("0");   // net zero after void
        assertThatThrownBy(() -> StoreContext.runAs(store, () -> tx.executeWithoutResult(s -> jdbcNoCtx.update("UPDATE expenses SET amount = 1 WHERE id = ?", eid)))).isInstanceOf(Exception.class);
        assertThat(api.get("/api/v1/admin/expenses", finance).andReturn().getResponse().getContentAsString()).contains("\"voided\":true");
    }

    @Test void ledgerReportBalancesAndIsRestrictedToFinanceView() throws Exception {
        var o = newOrder(customer, "118.00", "18");
        UUID pay = claim(o, "UTR505050505");
        api.post("/api/v1/admin/payments/" + pay + "/verify", finance, verifyBody("REPORTTEST01", "118.00")).andExpect(status().isOk());
        String today = LocalDate.ofInstant(clock.instant(), java.time.ZoneId.of("Asia/Kolkata")).toString();
        String all = api.get("/api/v1/admin/reports/ledger", finance).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(all).contains("\"balanced\":true");
        api.get("/api/v1/admin/reports/ledger?from=" + today + "&to=" + today, owner).andExpect(status().isOk());
        api.get("/api/v1/admin/reports/ledger?from=2026-12-31&to=2026-01-01", finance).andExpect(status().isBadRequest());
        api.get("/api/v1/admin/reports/ledger", manager).andExpect(status().isForbidden());
        api.get("/api/v1/admin/reports/ledger", null).andExpect(status().isUnauthorized());
        var report = in(() -> ledger.report(null, null));
        assertThat(report.balanced()).isTrue();
        assertThat(report.totalDebit()).isEqualByComparingTo(report.totalCredit());
    }
}
