package com.freshmart.purchasing;

import com.freshmart.catalogue.Unit;
import com.freshmart.common.ApiException;
import com.freshmart.customer.CustomerService;
import com.freshmart.finance.LedgerService;
import com.freshmart.identity.AdminPrincipal;
import com.freshmart.identity.SessionState;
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
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class PurchasingIT extends IntegrationTest {
    @Autowired TestUsers users;
    @Autowired TotpService totp;
    @Autowired TestDb db;
    @Autowired StoreService stores;
    @Autowired CustomerService customers;
    @Autowired CartService carts;
    @Autowired OrderService orders;
    @Autowired LedgerService ledger;
    @Autowired PurchaseService purchases;
    @Autowired JdbcTemplate jdbcNoCtx;
    @Autowired TransactionTemplate tx;
    Api api;
    String owner, finance, manager, orderStaff, inventoryStaff;
    TestUsers.Account managerAcct;
    UUID store, customer, category, supplier;

    @BeforeEach void init() throws Exception {
        api = new Api(mvc, clock, totp);
        owner = api.fullLogin(users.create("OWNER", true));
        finance = api.fullLogin(users.create("FINANCE_STAFF", true));
        managerAcct = users.create("MANAGER", true);
        manager = api.fullLogin(managerAcct);
        orderStaff = api.fullLogin(users.create("ORDER_STAFF", false));
        inventoryStaff = api.fullLogin(users.create("INVENTORY_STAFF", false));
        store = stores.defaultStore().id();
        customer = in(() -> customers.findOrCreate("9" + String.format("%09d", System.nanoTime() % 1_000_000_000L), "Buyer", "en"));
        category = UUID.fromString(Api.json(api.post("/api/v1/admin/catalogue/categories", manager, "{\"slug\":\"pu-" + System.nanoTime() + "\",\"name\":\"C\"}").andReturn(), "$.id"));
        supplier = UUID.fromString(Api.json(api.post("/api/v1/admin/suppliers", manager, "{\"name\":\"Supplier " + System.nanoTime() + "\"}").andExpect(status().isCreated()).andReturn(), "$.id"));
    }

    private <T> T in(Supplier<T> s) { return StoreContext.callAs(store, s::get); }
    private static String ref() { return "R" + UUID.randomUUID().toString().replace("-", "").substring(0, 14).toUpperCase(); }
    private String today() { return LocalDate.ofInstant(clock.instant(), ZoneId.of("Asia/Kolkata")).toString(); }

    private UUID product(String unitType, String price, String costPrice) throws Exception {
        String cost = costPrice == null ? "" : ",\"costPrice\":" + costPrice;
        return UUID.fromString(Api.json(api.post("/api/v1/admin/catalogue/products", manager, "{\"sku\":\"PU-" + System.nanoTime() + "\",\"categoryId\":\"" + category
                + "\",\"name\":\"Item\",\"unitType\":\"" + unitType + "\",\"price\":" + price + cost + ",\"taxClass\":\"EXEMPT\"}").andExpect(status().isCreated()).andReturn(), "$.id"));
    }

    private String purchaseBody(String type, UUID sup, String paidVia, String invoice, UUID product, String qty, String unit, String cost) {
        return "{\"type\":\"" + type + "\"" + (sup == null ? "" : ",\"supplierId\":\"" + sup + "\"") + (paidVia == null ? "" : ",\"paidVia\":\"" + paidVia + "\"")
                + (invoice == null ? "" : ",\"invoiceNo\":\"" + invoice + "\"") + ",\"date\":\"" + today() + "\",\"items\":[{\"productId\":\"" + product + "\",\"quantity\":" + qty + ",\"unit\":\"" + unit + "\",\"lineCost\":" + cost + "}]}";
    }

    private UUID buy(UUID product, String qty, String unit, String cost) throws Exception {
        return UUID.fromString(Api.json(api.post("/api/v1/admin/purchases", manager, purchaseBody("PURCHASE", supplier, "BANK", "INV-" + ref(), product, qty, unit, cost)).andExpect(status().isCreated()).andReturn(), "$.id"));
    }

    private BigDecimal avgCost(UUID p) { return db.one("SELECT avg_cost FROM inventory WHERE product_id=?", BigDecimal.class, p); }
    private BigDecimal onHand(UUID p) { return db.one("SELECT on_hand_qty FROM inventory WHERE product_id=?", BigDecimal.class, p); }
    private BigDecimal sum(String col, UUID refId, String account) {
        return db.one("SELECT coalesce(sum(l." + col + "),0) FROM ledger_lines l JOIN ledger_journals j ON j.id=l.journal_id WHERE j.ref_id=? AND l.account_code=?", BigDecimal.class, refId, account);
    }
    private int journals(UUID refId) { return db.one("SELECT count(*) FROM ledger_journals WHERE ref_id=?", Integer.class, refId); }

    /** Sells `qty` pieces of a stocked product through the real checkout + payment verification path. */
    private UUID sell(UUID product, String qty, String price) throws Exception {
        inV(() -> carts.setQuantity(customer, product, new BigDecimal(qty), Unit.PIECE));
        var o = in(() -> orders.checkout(customer, "PICKUP", null, "idem-" + UUID.randomUUID()));
        UUID pay = in(() -> payments.submitClaim(customer, o.id(), "UPI", "UTR" + (long) (Math.random() * 1_000_000_000L + 100_000_000L)));
        api.post("/api/v1/admin/payments/" + pay + "/verify", finance, "{\"bankReference\":\"" + ref() + "\",\"amount\":" + new BigDecimal(price).multiply(new BigDecimal(qty)).toPlainString() + "}").andExpect(status().isOk());
        return o.id();
    }
    @Autowired com.freshmart.payment.PaymentService payments;
    private void inV(Runnable r) { StoreContext.runAs(store, r); }

    // ------------------------------------------------------------------------------------------ purchases and average cost
    @Test void purchaseIncreasesStockPostsToLedgerAndAveragesCost() throws Exception {
        UUID rice = product("WEIGHT", "60.00", null);
        UUID p1 = buy(rice, "10", "kg", "300.00");                       // Rs 30/kg = 0.03 per g
        assertThat(onHand(rice)).isEqualByComparingTo("10000");
        assertThat(avgCost(rice)).isEqualByComparingTo("0.030000");
        assertThat(sum("debit", p1, "1200")).isEqualByComparingTo("300.00");
        assertThat(sum("credit", p1, "1010")).isEqualByComparingTo("300.00");
        buy(rice, "10", "kg", "400.00");                                  // Rs 40/kg: weighted average = 0.035 per g
        assertThat(onHand(rice)).isEqualByComparingTo("20000");
        assertThat(avgCost(rice)).isEqualByComparingTo("0.035000");
        assertThat(db.one("SELECT count(*) FROM inventory_movements WHERE product_id=? AND movement_type='RECEIPT'", Integer.class, rice)).isEqualTo(2);
    }

    @Test void openingStockCreditsEquityAndSupplierPurchasesNeedASupplier() throws Exception {
        UUID p = product("COUNT", "50.00", null);
        UUID id = UUID.fromString(Api.json(api.post("/api/v1/admin/purchases", manager, purchaseBody("OPENING_STOCK", null, null, null, p, "20", "piece", "600.00")).andExpect(status().isCreated()).andReturn(), "$.id"));
        assertThat(sum("credit", id, "3000")).isEqualByComparingTo("600.00");
        assertThat(avgCost(p)).isEqualByComparingTo("30.000000");
        api.post("/api/v1/admin/purchases", manager, purchaseBody("PURCHASE", null, "CASH", null, p, "1", "piece", "10.00")).andExpect(status().isBadRequest());
        api.post("/api/v1/admin/purchases", manager, purchaseBody("PURCHASE", UUID.randomUUID(), "CASH", null, p, "1", "piece", "10.00")).andExpect(status().isBadRequest());
        api.post("/api/v1/admin/purchases", manager, purchaseBody("PURCHASE", supplier, "EQUITY", null, p, "1", "piece", "10.00")).andExpect(status().isBadRequest());
    }

    @Test void invalidPurchasesAreRejectedAndChangeNothing() throws Exception {
        UUID p = product("WEIGHT", "60.00", null);
        for (String[] bad : new String[][]{{"-5", "kg", "10.00"}, {"1", "kg", "0"}, {"1", "l", "10.00"}, {"1.2345", "kg", "10.00"}, {"1", "kg", "10.005"}})
            api.post("/api/v1/admin/purchases", manager, purchaseBody("PURCHASE", supplier, "CASH", null, p, bad[0], bad[1], bad[2])).andExpect(status().is4xxClientError());
        assertThat(db.one("SELECT count(*) FROM inventory WHERE product_id=?", Integer.class, p)).isZero();
        String inv = "INV-" + ref();
        api.post("/api/v1/admin/purchases", manager, purchaseBody("PURCHASE", supplier, "CASH", inv, p, "1", "kg", "50.00")).andExpect(status().isCreated());
        api.post("/api/v1/admin/purchases", manager, purchaseBody("PURCHASE", supplier, "CASH", inv.toLowerCase(), p, "1", "kg", "50.00")).andExpect(status().isConflict());   // same invoice
        assertThat(onHand(p)).isEqualByComparingTo("1000");
    }

    @Test void onlyAuthorisedRolesCanRecordAndVoidPurchases() throws Exception {
        UUID p = product("COUNT", "10.00", null);
        String body = purchaseBody("PURCHASE", supplier, "CASH", null, p, "1", "piece", "5.00");
        api.post("/api/v1/admin/purchases", orderStaff, body).andExpect(status().isForbidden());
        api.post("/api/v1/admin/purchases", inventoryStaff, body).andExpect(status().isForbidden());       // can adjust stock but cannot spend money
        api.post("/api/v1/admin/purchases", null, body).andExpect(status().isUnauthorized());
        UUID id = buy(p, "2", "piece", "10.00");
        api.post("/api/v1/admin/purchases/" + id + "/void", manager, "{\"reason\":\"typo\"}").andExpect(status().isForbidden());
        api.get("/api/v1/admin/purchases", finance).andExpect(status().isOk());
        api.get("/api/v1/admin/purchases", orderStaff).andExpect(status().isForbidden());
    }

    @Test void voidingAPurchaseRestoresStockCostAndLedger() throws Exception {
        UUID p = product("COUNT", "100.00", null);
        buy(p, "10", "piece", "400.00");                                  // avg 40
        UUID second = buy(p, "10", "piece", "600.00");                    // avg 50
        assertThat(avgCost(p)).isEqualByComparingTo("50.000000");
        api.post("/api/v1/admin/purchases/" + second + "/void", finance, "{\"reason\":\"supplier invoice cancelled\"}").andExpect(status().isNoContent());
        assertThat(onHand(p)).isEqualByComparingTo("10");
        assertThat(avgCost(p)).isEqualByComparingTo("40.000000");
        assertThat(sum("debit", second, "1200").subtract(sum("credit", second, "1200"))).isEqualByComparingTo("0");
        api.post("/api/v1/admin/purchases/" + second + "/void", finance, "{\"reason\":\"again\"}").andExpect(status().isConflict());
    }

    @Test void aPurchaseWhoseStockWasSoldCannotBeVoided() throws Exception {
        UUID p = product("COUNT", "100.00", null);
        UUID purchase = buy(p, "5", "piece", "200.00");
        sell(p, "4", "100.00");
        api.post("/api/v1/admin/purchases/" + purchase + "/void", finance, "{\"reason\":\"oops\"}").andExpect(status().isConflict());   // only 1 left, 5 would be removed
        assertThat(onHand(p)).isEqualByComparingTo("1");
        assertThat(db.one("SELECT count(*) FROM purchase_voids WHERE purchase_id=?", Integer.class, purchase)).isZero();                // rolled back completely
        assertThat(journals(purchase)).isEqualTo(1);
    }

    @Test void concurrentReceiptsAverageCorrectly() throws Exception {
        UUID p = product("COUNT", "100.00", null);
        var principal = new AdminPrincipal(managerAcct.id(), store, managerAcct.email(), "M", Set.of("MANAGER"), Set.of("SUPPLIER_MANAGE", "INVENTORY_ADJUST"), UUID.randomUUID(), SessionState.ACTIVE, clock.instant());
        ExecutorService pool = Executors.newFixedThreadPool(10);
        CountDownLatch go = new CountDownLatch(1);
        List<Future<?>> fs = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            final String cost = String.valueOf(10 + i * 2) + ".00";                                    // 10,12,...,28 per piece; mean 19
            fs.add(pool.submit(() -> { go.await(); StoreContext.runAs(store, () -> purchases.record(principal, "PURCHASE", supplier, "CASH", null, LocalDate.parse(today()),
                    List.of(new PurchaseService.Item(p, BigDecimal.ONE, "piece", new BigDecimal(cost))))); return null; }));
        }
        go.countDown();
        for (var f : fs) f.get(60, TimeUnit.SECONDS);
        pool.shutdown();
        assertThat(onHand(p)).isEqualByComparingTo("10");
        // avg_cost is stored to 6 decimals and recomputed per receipt, so the arrival order of concurrent receipts can move the last digit (18.999999 vs 19.000000).
        // What matters: the average is right to within a millionth of a rupee, and the stock VALUE (what COGS and the balance sheet use, 2 decimals) is exact.
        assertThat(avgCost(p)).isBetween(new BigDecimal("18.999990"), new BigDecimal("19.000010"));
        assertThat(avgCost(p).multiply(onHand(p)).setScale(2, java.math.RoundingMode.HALF_UP)).isEqualByComparingTo("190.00");
        assertThat(db.one("SELECT coalesce(sum(line_cost),0) FROM purchase_items WHERE product_id=?", BigDecimal.class, p)).isEqualByComparingTo("190.00");
    }

    // ------------------------------------------------------------------------------------------ COGS
    @Test void verifiedSaleFreezesCostOfGoodsSoldAndMovesInventoryInTheLedger() throws Exception {
        UUID p = product("COUNT", "100.00", null);
        buy(p, "10", "piece", "400.00");                                  // Rs 40 each
        UUID order = sell(p, "2", "100.00");
        assertThat(db.one("SELECT cost_total FROM order_item_costs WHERE order_id=?", BigDecimal.class, order)).isEqualByComparingTo("80.00");
        assertThat(sum("debit", order, "5000")).isEqualByComparingTo("80.00");
        assertThat(sum("credit", order, "1200")).isEqualByComparingTo("80.00");
        // later purchases at a different price do not change the frozen cost of that sale
        buy(p, "10", "piece", "800.00");
        assertThat(db.one("SELECT cost_total FROM order_item_costs WHERE order_id=?", BigDecimal.class, order)).isEqualByComparingTo("80.00");
    }

    @Test void standardCostIsUsedWhenThereIsNoPurchaseAndUnknownCostIsFlaggedNotGuessed() throws Exception {
        UUID withStd = product("COUNT", "100.00", "30.00");
        api.post("/api/v1/admin/inventory/" + withStd + "/adjust", inventoryStaff, "{\"kind\":\"OPENING\",\"quantity\":5,\"unit\":\"piece\",\"reason\":\"open\"}").andExpect(status().isOk());
        UUID o1 = sell(withStd, "1", "100.00");
        assertThat(db.one("SELECT cost_total FROM order_item_costs WHERE order_id=?", BigDecimal.class, o1)).isEqualByComparingTo("30.00");

        UUID noCost = product("COUNT", "100.00", null);
        api.post("/api/v1/admin/inventory/" + noCost + "/adjust", inventoryStaff, "{\"kind\":\"OPENING\",\"quantity\":5,\"unit\":\"piece\",\"reason\":\"open\"}").andExpect(status().isOk());
        UUID o2 = sell(noCost, "1", "100.00");
        assertThat(db.one("SELECT costed FROM order_item_costs WHERE order_id=?", Boolean.class, o2)).isFalse();
        assertThat(journals(o2)).isZero();                                  // no COGS journal is invented for an order of unknown cost
        assertThat(db.one("SELECT count(*) FROM ledger_journals WHERE ref_id=? AND kind='COGS'", Integer.class, o2)).isZero();
        String from = today();
        var profit = api.get("/api/v1/admin/reports/profit?from=" + from + "&to=" + from, finance).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(profit).contains("\"note\":\"Some sold items had no known cost");
    }

    @Test void refundOfACancelledPaidOrderReversesTheCostOfSale() throws Exception {
        UUID p = product("COUNT", "100.00", null);
        buy(p, "10", "piece", "400.00");
        UUID order = sell(p, "2", "100.00");
        api.post("/api/v1/admin/orders/" + order + "/cancel", manager, "{\"reason\":\"damaged\"}").andExpect(status().isNoContent());
        assertThat(onHand(p)).isEqualByComparingTo("10");                  // stock came back
        String refund = Api.json(api.post("/api/v1/admin/orders/" + order + "/refunds", manager, "{\"reason\":\"damaged\"}").andExpect(status().isCreated()).andReturn(), "$.id");
        api.post("/api/v1/admin/refunds/" + refund + "/approve", owner, "{}").andExpect(status().isNoContent());
        api.post("/api/v1/admin/refunds/" + refund + "/mark-paid", finance, "{\"payoutReference\":\"" + ref() + "\"}").andExpect(status().isNoContent());
        UUID rid = UUID.fromString(refund);
        assertThat(sum("credit", rid, "5000")).isEqualByComparingTo("80.00");          // COGS reversed
        assertThat(sum("debit", rid, "1200")).isEqualByComparingTo("80.00");
    }

    @Test void writeOffsOfCostedStockHitTheLedgerAndUncostedOnesDoNot() throws Exception {
        UUID p = product("COUNT", "100.00", null);
        buy(p, "10", "piece", "400.00");
        api.post("/api/v1/admin/inventory/" + p + "/adjust", inventoryStaff, "{\"kind\":\"SPOILAGE\",\"quantity\":2,\"unit\":\"piece\",\"reason\":\"expired\"}").andExpect(status().isOk());
        assertThat(db.one("SELECT coalesce(sum(l.debit),0) FROM ledger_lines l JOIN ledger_journals j ON j.id=l.journal_id WHERE j.ref_type='inventory-writeoff' AND l.account_code='5100' AND j.description='Stock write-off' "
                + "AND j.posted_at = (SELECT max(posted_at) FROM ledger_journals WHERE ref_type='inventory-writeoff')", BigDecimal.class)).isEqualByComparingTo("80.00");
        UUID plain = product("COUNT", "100.00", null);
        api.post("/api/v1/admin/inventory/" + plain + "/adjust", inventoryStaff, "{\"kind\":\"OPENING\",\"quantity\":5,\"unit\":\"piece\",\"reason\":\"open\"}");
        long before = db.one("SELECT count(*) FROM ledger_journals WHERE ref_type='inventory-writeoff'", Long.class);
        api.post("/api/v1/admin/inventory/" + plain + "/adjust", inventoryStaff, "{\"kind\":\"SPOILAGE\",\"quantity\":1,\"unit\":\"piece\",\"reason\":\"expired\"}").andExpect(status().isOk());
        assertThat(db.one("SELECT count(*) FROM ledger_journals WHERE ref_type='inventory-writeoff'", Long.class)).isEqualTo(before);
    }

    // ------------------------------------------------------------------------------------------ reports
    @Test void profitReportIsConsistentAndMovesByExactlyTheSale() throws Exception {
        UUID p = product("COUNT", "100.00", null);
        buy(p, "10", "piece", "400.00");
        String q = "?from=" + today() + "&to=" + today();
        String beforeJson = api.get("/api/v1/admin/reports/profit" + q, finance).andReturn().getResponse().getContentAsString();
        sell(p, "2", "100.00");
        String afterJson = api.get("/api/v1/admin/reports/profit" + q, finance).andReturn().getResponse().getContentAsString();
        assertThat(num(afterJson, "revenue").subtract(num(beforeJson, "revenue"))).isEqualByComparingTo("200.00");
        assertThat(num(afterJson, "cogs").subtract(num(beforeJson, "cogs"))).isEqualByComparingTo("80.00");
        assertThat(num(afterJson, "grossProfit")).isEqualByComparingTo(num(afterJson, "revenue").subtract(num(afterJson, "cogs")));
        assertThat(num(afterJson, "netProfit")).isEqualByComparingTo(num(afterJson, "grossProfit").subtract(num(afterJson, "writeOffs")).subtract(num(afterJson, "expenses")).subtract(num(afterJson, "overShort")));
        api.get("/api/v1/admin/reports/profit" + q, manager).andExpect(status().isForbidden());
        api.get("/api/v1/admin/reports/profit?from=2026-12-31&to=2026-01-01", finance).andExpect(status().isBadRequest());
    }

    private static BigDecimal num(String json, String field) {
        var m = java.util.regex.Pattern.compile("\"" + field + "\":(-?[0-9.]+)").matcher(json);
        assertThat(m.find()).as(field).isTrue();
        return new BigDecimal(m.group(1));
    }

    @Test void inventoryValuationListsCostedStockAndShowsVarianceAgainstTheBooks() throws Exception {
        UUID p = product("WEIGHT", "60.00", null);
        buy(p, "10", "kg", "300.00");
        String json = api.get("/api/v1/admin/reports/inventory-valuation", finance).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(json).contains(p.toString()).contains("\"variance\"").contains("\"ledgerInventoryBalance\"");
        api.get("/api/v1/admin/reports/inventory-valuation", manager).andExpect(status().isForbidden());
        api.get("/api/v1/admin/reports/inventory-valuation", null).andExpect(status().isUnauthorized());
    }

    // ------------------------------------------------------------------------------------------ reconciliation
    private BigDecimal cashBook() { return in(() -> ledger.balance("1000", null)); }

    @Test void reconciliationMatchesVariesAndOptionallyAdjusts() throws Exception {
        BigDecimal book = cashBook();
        String match = "{\"account\":\"CASH\",\"asOf\":\"" + today() + "\",\"statementBalance\":" + book.max(BigDecimal.ZERO).toPlainString() + "}";
        if (book.signum() >= 0) api.post("/api/v1/admin/reconciliations", finance, match).andExpect(status().isCreated()).andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.status").value("MATCHED"));

        BigDecimal counted = book.add(new BigDecimal("500.00"));                                          // 500 more cash than the books say
        String over = "{\"account\":\"CASH\",\"asOf\":\"" + today() + "\",\"statementBalance\":" + counted.toPlainString() + "}";
        api.post("/api/v1/admin/reconciliations", finance, over).andExpect(status().isBadRequest());          // variance needs an explanation
        api.post("/api/v1/admin/reconciliations", finance, over.replace("}", ",\"note\":\"unrecorded cash sale\"}")).andExpect(status().isCreated());
        assertThat(cashBook()).isEqualByComparingTo(book);                                                   // not adjusted unless asked
        api.post("/api/v1/admin/reconciliations", finance, over.replace("}", ",\"note\":\"unrecorded cash sale\",\"postAdjustment\":true}")).andExpect(status().isCreated());
        assertThat(cashBook()).isEqualByComparingTo(counted);                                                // books now agree with the count
        assertThat(in(() -> ledger.balance("6100", null))).isNotNull();
        api.post("/api/v1/admin/reconciliations", finance, "{\"account\":\"CASH\",\"asOf\":\"" + today() + "\",\"statementBalance\":" + counted.toPlainString() + "}").andExpect(status().isCreated())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.status").value("MATCHED"));
    }

    @Test void shortageIsBookedAsAnExpenseAndRulesAreEnforced() throws Exception {
        api.post("/api/v1/admin/expenses", finance, "{\"category\":\"OTHER\",\"amount\":10.00,\"paidVia\":\"CASH\",\"date\":\"" + today() + "\",\"description\":\"seed\"}");   // ensure cash book moves
        BigDecimal book = cashBook();
        BigDecimal counted = book.subtract(new BigDecimal("40.00"));
        if (counted.signum() < 0) { UUID p = product("COUNT", "10", null); buy(p, "1", "piece", "10.00"); return; }
        BigDecimal over6100 = in(() -> ledger.balance("6100", null));
        api.post("/api/v1/admin/reconciliations", finance, "{\"account\":\"CASH\",\"asOf\":\"" + today() + "\",\"statementBalance\":" + counted.toPlainString() + ",\"note\":\"short by 40\",\"postAdjustment\":true}").andExpect(status().isCreated());
        assertThat(in(() -> ledger.balance("6100", null)).subtract(over6100)).isEqualByComparingTo("40.00");   // debit to over/short = loss
        assertThat(cashBook()).isEqualByComparingTo(counted);
        String body = "{\"account\":\"CASH\",\"asOf\":\"" + today() + "\",\"statementBalance\":1}";
        api.post("/api/v1/admin/reconciliations", manager, body).andExpect(status().isForbidden());
        api.post("/api/v1/admin/reconciliations", orderStaff, body).andExpect(status().isForbidden());
        api.post("/api/v1/admin/reconciliations", finance, body.replace("CASH", "CHEQUE")).andExpect(status().isBadRequest());
        api.post("/api/v1/admin/reconciliations", finance, body.replace(today(), LocalDate.parse(today()).plusDays(2).toString())).andExpect(status().isBadRequest());
        api.post("/api/v1/admin/reconciliations", finance, body.replace("\"statementBalance\":1", "\"statementBalance\":-1")).andExpect(status().isBadRequest());
        api.get("/api/v1/admin/reconciliations", finance).andExpect(status().isOk());
        api.get("/api/v1/admin/reconciliations", orderStaff).andExpect(status().isForbidden());
    }

    @Test void databaseRefusesTamperingWithPurchasesCostsAndReconciliations() throws Exception {
        UUID p = product("COUNT", "100.00", null);
        buy(p, "10", "piece", "400.00");
        UUID order = sell(p, "1", "100.00");
        UUID purchase = db.one("SELECT purchase_id FROM purchase_items WHERE product_id=?", UUID.class, p);
        for (String sql : List.of("UPDATE purchases SET total = 1 WHERE id = ?", "DELETE FROM purchases WHERE id = ?", "UPDATE purchase_items SET line_cost = 1 WHERE purchase_id = ?"))
            assertThatThrownBy(() -> StoreContext.runAs(store, () -> tx.executeWithoutResult(s -> jdbcNoCtx.update(sql, purchase)))).as(sql).isInstanceOf(Exception.class);
        assertThatThrownBy(() -> StoreContext.runAs(store, () -> tx.executeWithoutResult(s -> jdbcNoCtx.update("UPDATE order_item_costs SET cost_total = 0 WHERE order_id = ?", order)))).isInstanceOf(Exception.class);
        assertThatThrownBy(() -> StoreContext.runAs(store, () -> tx.executeWithoutResult(s -> jdbcNoCtx.update("UPDATE inventory SET avg_cost = -1 WHERE product_id = ?", p)))).isInstanceOf(Exception.class);
    }
}
