package com.freshmart.payment;

import com.freshmart.audit.AuditService;
import com.freshmart.common.ApiException;
import com.freshmart.finance.Accounts;
import com.freshmart.finance.LedgerService;
import com.freshmart.identity.AdminPrincipal;
import com.freshmart.orders.OrderService;
import com.freshmart.orders.OrderStatus;
import com.freshmart.purchasing.CogsService;
import com.freshmart.store.StoreContext;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.*;

/**
 * Manual UPI / bank / cash payments. Nothing a customer sends (UTR text, screenshot) can move an order to paid:
 * only a staff member holding PAYMENT_VERIFY (with fresh MFA, enforced at the controller) can verify a payment, and
 * verification, order confirmation (stock sale) and ledger posting commit atomically or not at all.
 */
@Service
public class PaymentService {
    public record PaymentView(UUID id, UUID orderId, String orderNo, BigDecimal orderTotal, String source, String method, String status, String claimedRef,
                              String bankReference, BigDecimal amount, UUID verifiedBy, Instant verifiedAt, String rejectReason, Instant createdAt) {}

    private static final Duration VERIFICATION_WINDOW = Duration.ofHours(4);
    private static final int MAX_PAYMENT_ATTEMPTS_PER_ORDER = 5;

    private final JdbcClient jdbc;
    private final OrderService orders;
    private final LedgerService ledger;
    private final AuditService audit;
    private final Clock clock;
    private final CogsService cogs;

    public PaymentService(JdbcClient jdbc, OrderService orders, LedgerService ledger, AuditService audit, Clock clock, CogsService cogs) {
        this.jdbc = jdbc; this.orders = orders; this.ledger = ledger; this.audit = audit; this.clock = clock; this.cogs = cogs;
    }

    // ------------------------------------------------------------------ customer claim (internal API, WhatsApp flow in Phase 5)
    /** Records what the customer says they paid. This is a CLAIM: the order stays unpaid until staff verify it. */
    @Transactional
    public UUID submitClaim(UUID customerId, UUID orderId, String method, String claimedRef) {
        UUID store = StoreContext.require();
        if (!Set.of("UPI", "BANK_TRANSFER").contains(method)) throw ApiException.badRequest("INVALID_METHOD", "Online payment method must be UPI or BANK_TRANSFER");
        String ref = claimedRef == null ? null : claimedRef.trim().toUpperCase(Locale.ROOT);
        if (ref != null && !ref.matches("[A-Z0-9]{6,30}")) throw ApiException.badRequest("INVALID_REFERENCE", "Reference must be 6-30 letters or digits");
        var o = orders.get(store, orderId);
        if (!o.customerId().equals(customerId)) throw ApiException.notFound("Order");
        if (o.status() != OrderStatus.PENDING_PAYMENT) throw ApiException.conflict("ORDER_NOT_PAYABLE", "Order is not awaiting payment");
        long attempts = jdbc.sql("SELECT count(*) FROM payments WHERE store_id=:s AND order_id=:o").param("s", store).param("o", orderId).query(Long.class).single();
        if (attempts >= MAX_PAYMENT_ATTEMPTS_PER_ORDER) throw ApiException.conflict("TOO_MANY_ATTEMPTS", "Too many payment attempts; contact the shop");
        UUID id = UUID.randomUUID();
        try {
            insert(store, id, orderId, "CUSTOMER_CLAIM", method, ref);
        } catch (DuplicateKeyException e) {
            throw ApiException.conflict("CLAIM_REJECTED", "A payment claim is already pending for this order, or this reference was already used");
        }
        orders.extendPaymentWindow(orderId, clock.instant().plus(VERIFICATION_WINDOW));          // staff need time; stock stays held
        audit.record(null, "customer:" + customerId, "PAYMENT_CLAIM_SUBMITTED", "payment", id.toString(), Map.of("orderId", orderId.toString(), "method", method));
        return id;
    }

    // ------------------------------------------------------------------ staff
    /** Staff received money themselves (cash at counter, or matched a statement line with no customer claim). Same rules as verify. */
    @Transactional
    public PaymentView recordAndVerify(AdminPrincipal p, UUID orderId, String method, String bankReference, BigDecimal amount) {
        UUID store = p.storeId();
        if (!Set.of("UPI", "BANK_TRANSFER", "CASH").contains(method)) throw ApiException.badRequest("INVALID_METHOD", "Unknown payment method");
        orders.get(store, orderId);
        UUID id = UUID.randomUUID();
        try {
            insert(store, id, orderId, "STAFF_RECORDED", method, null);
        } catch (DuplicateKeyException e) {
            throw ApiException.conflict("PAYMENT_PENDING", "A payment claim is already pending for this order; verify or reject it instead");
        }
        return verify(p, id, bankReference, amount);
    }

    @Transactional
    public PaymentView verify(AdminPrincipal p, UUID paymentId, String bankReference, BigDecimal amount) {
        UUID store = p.storeId();
        var pay = lock(store, paymentId);
        if (!pay.status().equals("SUBMITTED")) throw ApiException.conflict("PAYMENT_FINAL", "Payment was already " + pay.status());
        var order = orders.get(store, pay.orderId());
        if (amount == null || amount.stripTrailingZeros().scale() > 2 || amount.compareTo(order.total()) != 0)
            throw ApiException.conflict("AMOUNT_MISMATCH", "Amount received must equal the order total of " + order.total().toPlainString() + "; do not verify partial or excess payments");
        String ref = bankReference == null ? null : bankReference.trim().toUpperCase(Locale.ROOT);
        if (!pay.method().equals("CASH") && (ref == null || !ref.matches("[A-Z0-9]{6,40}")))
            throw ApiException.badRequest("BANK_REFERENCE_REQUIRED", "Enter the UTR / bank reference exactly as shown on the bank or UPI statement (6-40 letters or digits)");
        if (pay.method().equals("CASH") && ref != null && !ref.matches("[A-Z0-9]{6,40}")) throw ApiException.badRequest("INVALID_REFERENCE", "Invalid receipt reference");
        try {
            jdbc.sql("UPDATE payments SET status='VERIFIED', amount=:a, bank_reference=:r, verified_by=:u, verified_at=:at WHERE id=:id AND store_id=:s AND status='SUBMITTED'")
                    .param("a", amount.setScale(2)).param("r", ref).param("u", p.userId()).param("at", Timestamp.from(clock.instant())).param("id", paymentId).param("s", store).update();
        } catch (DuplicateKeyException e) {
            throw ApiException.conflict("BANK_REFERENCE_ALREADY_USED", "This bank reference has already verified another payment");
        }
        orders.confirmPayment(pay.orderId(), paymentId.toString());      // throws (and rolls everything back) if the order is no longer payable or stock is gone
        String asset = pay.method().equals("CASH") ? Accounts.CASH : Accounts.BANK;
        BigDecimal netSales = order.subtotal().subtract(order.taxIncluded());
        ledger.post("payment", paymentId, "RECEIPT", "Sale " + order.orderNo(), p.userId(), List.of(
                LedgerService.Line.dr(asset, order.total()), LedgerService.Line.cr(Accounts.SALES, netSales),
                LedgerService.Line.cr(Accounts.GST_PAYABLE, order.taxIncluded()), LedgerService.Line.cr(Accounts.DELIVERY_INCOME, order.deliveryFee())));
        cogs.recordSale(pay.orderId(), p.userId());                     // freeze cost of goods sold in the same transaction
        audit.record(p.userId(), p.email(), "PAYMENT_VERIFIED", "payment", paymentId.toString(),
                Map.of("orderId", pay.orderId().toString(), "orderNo", order.orderNo(), "amount", amount, "method", pay.method(), "source", pay.source(), "bankReference", String.valueOf(ref)));
        return get(store, paymentId);
    }

    @Transactional
    public void reject(AdminPrincipal p, UUID paymentId, String reason) {
        if (reason == null || reason.isBlank() || reason.length() > 300) throw ApiException.badRequest("REASON_REQUIRED", "A reason (max 300 characters) is required");
        var pay = lock(p.storeId(), paymentId);
        if (!pay.status().equals("SUBMITTED")) throw ApiException.conflict("PAYMENT_FINAL", "Payment was already " + pay.status());
        jdbc.sql("UPDATE payments SET status='REJECTED', reject_reason=:r, verified_by=:u, verified_at=:at WHERE id=:id AND store_id=:s AND status='SUBMITTED'")
                .param("r", reason.trim()).param("u", p.userId()).param("at", Timestamp.from(clock.instant())).param("id", paymentId).param("s", p.storeId()).update();
        audit.record(p.userId(), p.email(), "PAYMENT_REJECTED", "payment", paymentId.toString(), Map.of("orderId", pay.orderId().toString(), "reason", reason.trim()));
    }

    @Transactional(readOnly = true)
    public List<PaymentView> list(UUID store, String status, int page, int size) {
        int sz = Math.max(1, Math.min(size, 100));
        return jdbc.sql(SELECT + " WHERE p.store_id=:s AND (CAST(:st AS text) IS NULL OR p.status=:st) ORDER BY p.created_at DESC, p.id LIMIT :l OFFSET :o")
                .param("s", store).param("st", status).param("l", sz).param("o", Math.max(0, page) * sz).query(this::map).list();
    }

    @Transactional(readOnly = true)
    public PaymentView get(UUID store, UUID id) {
        return jdbc.sql(SELECT + " WHERE p.store_id=:s AND p.id=:id").param("s", store).param("id", id).query(this::map).optional().orElseThrow(() -> ApiException.notFound("Payment"));
    }

    // ------------------------------------------------------------------ helpers
    private static final String SELECT = """
            SELECT p.id, p.order_id, o.order_no, o.total, p.source, p.method, p.status, p.claimed_ref, p.bank_reference, p.amount, p.verified_by, p.verified_at,
                   p.reject_reason, p.created_at FROM payments p JOIN orders o ON o.id = p.order_id AND o.store_id = p.store_id""";

    private PaymentView map(java.sql.ResultSet rs, int i) throws java.sql.SQLException {
        return new PaymentView((UUID) rs.getObject(1), (UUID) rs.getObject(2), rs.getString(3), rs.getBigDecimal(4), rs.getString(5), rs.getString(6), rs.getString(7),
                rs.getString(8), rs.getString(9), rs.getBigDecimal(10), (UUID) rs.getObject(11), rs.getTimestamp(12) == null ? null : rs.getTimestamp(12).toInstant(),
                rs.getString(13), rs.getTimestamp(14).toInstant());
    }

    private record Locked(UUID orderId, String status, String method, String source) {}

    private Locked lock(UUID store, UUID id) {
        return jdbc.sql("SELECT order_id, status, method, source FROM payments WHERE id=:id AND store_id=:s FOR UPDATE").param("id", id).param("s", store)
                .query((rs, i) -> new Locked((UUID) rs.getObject(1), rs.getString(2), rs.getString(3), rs.getString(4))).optional().orElseThrow(() -> ApiException.notFound("Payment"));
    }

    private void insert(UUID store, UUID id, UUID orderId, String source, String method, String claimedRef) {
        jdbc.sql("INSERT INTO payments(id, store_id, order_id, source, method, claimed_ref, created_at) VALUES (:id,:s,:o,:src,:m,:c,:at)")
                .param("id", id).param("s", store).param("o", orderId).param("src", source).param("m", method).param("c", claimedRef).param("at", Timestamp.from(clock.instant())).update();
    }
}
