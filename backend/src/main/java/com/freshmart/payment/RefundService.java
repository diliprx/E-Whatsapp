package com.freshmart.payment;

import com.freshmart.audit.AuditService;
import com.freshmart.common.ApiException;
import com.freshmart.finance.LedgerService;
import com.freshmart.identity.AdminPrincipal;
import com.freshmart.orders.OrderService;
import com.freshmart.orders.OrderStatus;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.*;

/**
 * Refunds are a three-step, separately authorised workflow: REQUEST (order staff) -> APPROVE (owner only, REFUND_APPROVE) ->
 * PAID (finance, PAYMENT_VERIFY; records the payout reference after the money really moved). Full refunds only; the ledger is
 * corrected with a reversing journal. The approver cannot be the requester, except that the owner of a one-person shop may
 * approve their own request (flagged and audited).
 */
@Service
public class RefundService {
    public record RefundView(UUID id, UUID orderId, String orderNo, BigDecimal amount, String status, String reason, UUID requestedBy, UUID decidedBy,
                             boolean selfApproved, String payoutReference, Instant createdAt) {}

    private final JdbcClient jdbc;
    private final OrderService orders;
    private final LedgerService ledger;
    private final AuditService audit;
    private final Clock clock;

    public RefundService(JdbcClient jdbc, OrderService orders, LedgerService ledger, AuditService audit, Clock clock) {
        this.jdbc = jdbc; this.orders = orders; this.ledger = ledger; this.audit = audit; this.clock = clock;
    }

    @Transactional
    public UUID request(AdminPrincipal p, UUID orderId, String reason) {
        if (reason == null || reason.isBlank() || reason.length() > 300) throw ApiException.badRequest("REASON_REQUIRED", "A reason (max 300 characters) is required");
        var o = orders.get(p.storeId(), orderId);
        if (o.status() != OrderStatus.CANCELLED || !o.refundRequired()) throw ApiException.conflict("REFUND_NOT_APPLICABLE", "Only cancelled orders with a received payment can be refunded");
        var pay = jdbc.sql("SELECT id, amount FROM payments WHERE store_id=:s AND order_id=:o AND status='VERIFIED'").param("s", p.storeId()).param("o", orderId)
                .query((rs, i) -> Map.entry((UUID) rs.getObject(1), rs.getBigDecimal(2))).optional().orElseThrow(() -> ApiException.conflict("NO_VERIFIED_PAYMENT", "No verified payment exists for this order"));
        UUID id = UUID.randomUUID();
        try {
            jdbc.sql("INSERT INTO refunds(id, store_id, order_id, payment_id, amount, reason, requested_by, created_at) VALUES (:id,:s,:o,:p,:a,:r,:u,:at)")
                    .param("id", id).param("s", p.storeId()).param("o", orderId).param("p", pay.getKey()).param("a", pay.getValue()).param("r", reason.trim())
                    .param("u", p.userId()).param("at", Timestamp.from(clock.instant())).update();
        } catch (DuplicateKeyException e) { throw ApiException.conflict("REFUND_EXISTS", "A refund already exists for this order"); }
        audit.record(p.userId(), p.email(), "REFUND_REQUESTED", "refund", id.toString(), Map.of("orderId", orderId.toString(), "amount", pay.getValue(), "reason", reason.trim()));
        return id;
    }

    @Transactional
    public void approve(AdminPrincipal p, UUID refundId, String note) {
        var r = lock(p.storeId(), refundId);
        if (!r.status().equals("REQUESTED")) throw ApiException.conflict("REFUND_STATE", "Refund is " + r.status());
        boolean self = r.requestedBy().equals(p.userId());
        if (self && !p.roles().contains("OWNER")) throw ApiException.forbidden("SEPARATION_OF_DUTIES", "You cannot approve your own refund request");
        jdbc.sql("UPDATE refunds SET status='APPROVED', decided_by=:u, decided_at=:at, self_approved=:self, decision_note=:n WHERE id=:id AND store_id=:s AND status='REQUESTED'")
                .param("u", p.userId()).param("at", Timestamp.from(clock.instant())).param("self", self).param("n", note).param("id", refundId).param("s", p.storeId()).update();
        audit.record(p.userId(), p.email(), self ? "REFUND_SELF_APPROVED" : "REFUND_APPROVED", "refund", refundId.toString(), Map.of("amount", r.amount()));
    }

    @Transactional
    public void reject(AdminPrincipal p, UUID refundId, String note) {
        if (note == null || note.isBlank()) throw ApiException.badRequest("REASON_REQUIRED", "A reason is required");
        var r = lock(p.storeId(), refundId);
        if (!r.status().equals("REQUESTED")) throw ApiException.conflict("REFUND_STATE", "Refund is " + r.status());
        jdbc.sql("UPDATE refunds SET status='REJECTED', decided_by=:u, decided_at=:at, decision_note=:n WHERE id=:id AND store_id=:s AND status='REQUESTED'")
                .param("u", p.userId()).param("at", Timestamp.from(clock.instant())).param("n", note.trim()).param("id", refundId).param("s", p.storeId()).update();
        audit.record(p.userId(), p.email(), "REFUND_REJECTED", "refund", refundId.toString(), Map.of("note", note.trim()));
    }

    /** Called after the money has actually been returned to the customer outside this system. */
    @Transactional
    public void markPaid(AdminPrincipal p, UUID refundId, String payoutReference) {
        String ref = payoutReference == null ? null : payoutReference.trim().toUpperCase(Locale.ROOT);
        if (ref == null || !ref.matches("[A-Z0-9]{6,40}")) throw ApiException.badRequest("PAYOUT_REFERENCE_REQUIRED", "Enter the payout reference (6-40 letters or digits)");
        var r = lock(p.storeId(), refundId);
        if (!r.status().equals("APPROVED")) throw ApiException.conflict("REFUND_STATE", "Refund must be approved first (it is " + r.status() + ")");
        jdbc.sql("UPDATE refunds SET status='PAID', paid_by=:u, paid_at=:at, payout_reference=:ref WHERE id=:id AND store_id=:s AND status='APPROVED'")
                .param("u", p.userId()).param("at", Timestamp.from(clock.instant())).param("ref", ref).param("id", refundId).param("s", p.storeId()).update();
        ledger.reverse("payment", r.paymentId(), "RECEIPT", "refund", refundId, "REFUND", "Refund of order " + r.orderId(), p.userId());
        if (ledger.exists("order", r.orderId(), "COGS"))                // goods came back to stock when the order was cancelled: undo the cost of sale
            ledger.reverse("order", r.orderId(), "COGS", "refund", refundId, "COGS_REVERSAL", "Cost of sale reversed on refund", p.userId());
        audit.record(p.userId(), p.email(), "REFUND_PAID", "refund", refundId.toString(), Map.of("amount", r.amount(), "payoutReference", ref));
    }

    @Transactional(readOnly = true)
    public List<RefundView> list(UUID store, String status) {
        return jdbc.sql("""
                SELECT r.id, r.order_id, o.order_no, r.amount, r.status, r.reason, r.requested_by, r.decided_by, r.self_approved, r.payout_reference, r.created_at
                FROM refunds r JOIN orders o ON o.id = r.order_id AND o.store_id = r.store_id
                WHERE r.store_id=:s AND (CAST(:st AS text) IS NULL OR r.status=:st) ORDER BY r.created_at DESC LIMIT 100""").param("s", store).param("st", status)
                .query((rs, i) -> new RefundView((UUID) rs.getObject(1), (UUID) rs.getObject(2), rs.getString(3), rs.getBigDecimal(4), rs.getString(5), rs.getString(6),
                        (UUID) rs.getObject(7), (UUID) rs.getObject(8), rs.getBoolean(9), rs.getString(10), rs.getTimestamp(11).toInstant())).list();
    }

    private record Locked(String status, UUID requestedBy, UUID paymentId, UUID orderId, BigDecimal amount) {}

    private Locked lock(UUID store, UUID id) {
        return jdbc.sql("SELECT status, requested_by, payment_id, order_id, amount FROM refunds WHERE id=:id AND store_id=:s FOR UPDATE").param("id", id).param("s", store)
                .query((rs, i) -> new Locked(rs.getString(1), (UUID) rs.getObject(2), (UUID) rs.getObject(3), (UUID) rs.getObject(4), rs.getBigDecimal(5))).optional().orElseThrow(() -> ApiException.notFound("Refund"));
    }
}
