package com.freshmart.promotion;

import com.freshmart.audit.AuditService;
import com.freshmart.common.ApiException;
import com.freshmart.orders.DiscountPolicy;
import com.freshmart.orders.OrderStatusChanged;
import com.freshmart.store.StoreContext;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Decides discounts for the order module (coupon + loyalty points) and keeps them consistent with the order lifecycle.
 * <ul>
 *   <li>The server alone computes every amount; callers send only a coupon code and a yes/no for points.</li>
 *   <li>Checkout locks the coupon row and the loyalty account, so concurrent checkouts cannot exceed a usage limit or spend the same points twice
 *       (the database also refuses a negative balance).</li>
 *   <li>Coupon: reserved at checkout, confirmed when payment is verified, released when the order is cancelled or expires.</li>
 *   <li>Points: deducted at checkout, restored if the order is cancelled or expires, earned (on the amount actually paid for goods) when the order is delivered or collected.</li>
 * </ul>
 * Discounts reduce the order's goods total before it is frozen, so the ledger, GST and margin reports see the real, discounted sale.
 */
@Service
public class PromotionService implements DiscountPolicy {
    private static final Pattern CODE = Pattern.compile("^[A-Z0-9]{4,20}$");
    private static final BigDecimal HUNDRED = new BigDecimal("100");
    private static final BigDecimal ONE = BigDecimal.ONE.setScale(2);

    private final JdbcClient jdbc;
    private final Clock clock;
    private final AuditService audit;
    private final int rupeesPerPoint;
    private final BigDecimal pointValue;
    private final int maxRedeemPercent;

    public PromotionService(JdbcClient jdbc, Clock clock, AuditService audit,
                            @Value("${app.loyalty.rupees-per-point:100}") int rupeesPerPoint,
                            @Value("${app.loyalty.point-value:1.00}") BigDecimal pointValue,
                            @Value("${app.loyalty.max-redeem-percent:20}") int maxRedeemPercent) {
        this.jdbc = jdbc; this.clock = clock; this.audit = audit;
        if (rupeesPerPoint < 1 || pointValue.signum() <= 0 || maxRedeemPercent < 0 || maxRedeemPercent > 50) throw new IllegalStateException("Invalid loyalty configuration");
        this.rupeesPerPoint = rupeesPerPoint; this.pointValue = pointValue.setScale(2, RoundingMode.UNNECESSARY); this.maxRedeemPercent = maxRedeemPercent;
    }

    public int rupeesPerPoint() { return rupeesPerPoint; }
    public BigDecimal pointValue() { return pointValue; }

    private record Coupon(UUID id, String kind, BigDecimal value, BigDecimal minOrder, BigDecimal maxDiscount, Instant from, Instant to, Integer totalLimit, int perCustomer, boolean firstOnly, boolean active) {}

    // ------------------------------------------------------------------ pricing
    @Override
    @Transactional
    public Plan plan(Request r, boolean forCheckout) {
        UUID store = StoreContext.require();
        BigDecimal list = r.listSubtotal();
        UUID couponId = null;
        BigDecimal couponAmount = BigDecimal.ZERO.setScale(2);
        if (r.couponCode() != null && !r.couponCode().isBlank()) {
            String code = r.couponCode().trim().toUpperCase(Locale.ROOT);
            // One message for unknown / switched-off / expired / not-yet-valid codes, so codes cannot be probed one by one.
            Coupon c = find(store, code, forCheckout).filter(k -> k.active() && !clock.instant().isBefore(k.from()) && clock.instant().isBefore(k.to()))
                    .orElseThrow(() -> ApiException.conflict("COUPON_INVALID", "This coupon is not valid"));
            if (list.compareTo(c.minOrder()) < 0) throw ApiException.conflict("COUPON_MIN_ORDER", "This coupon needs an order of at least Rs " + c.minOrder().toPlainString());
            if (c.firstOnly() && r.hasPaidOrder()) throw ApiException.conflict("COUPON_FIRST_ORDER_ONLY", "This coupon is for first orders only");
            if (c.totalLimit() != null && used(store, c.id(), null) >= c.totalLimit()) throw ApiException.conflict("COUPON_EXHAUSTED", "This coupon has been fully used");
            if (used(store, c.id(), r.customerId()) >= c.perCustomer()) throw ApiException.conflict("COUPON_ALREADY_USED", "You have already used this coupon");
            BigDecimal amt = c.kind().equals("PERCENT") ? list.multiply(c.value()).divide(HUNDRED, 2, RoundingMode.HALF_UP) : c.value();
            if (c.maxDiscount() != null && amt.compareTo(c.maxDiscount()) > 0) amt = c.maxDiscount();
            BigDecimal ceiling = list.subtract(ONE);                                   // the customer always pays at least Re 1 for goods
            if (amt.compareTo(ceiling) > 0) amt = ceiling;
            if (amt.signum() <= 0) throw ApiException.conflict("COUPON_NOT_APPLICABLE", "This coupon does not apply to this order");
            couponId = c.id();
            couponAmount = amt.setScale(2, RoundingMode.HALF_UP);
        }
        int points = 0;
        BigDecimal pointsAmount = BigDecimal.ZERO.setScale(2);
        if (r.redeemPoints()) {
            int balance = balance(store, r.customerId(), forCheckout);
            BigDecimal room = list.subtract(couponAmount).multiply(BigDecimal.valueOf(maxRedeemPercent)).divide(HUNDRED, 2, RoundingMode.DOWN);
            int allowed = room.divide(pointValue, 0, RoundingMode.DOWN).intValue();
            points = Math.max(0, Math.min(balance, allowed));
            pointsAmount = pointValue.multiply(BigDecimal.valueOf(points)).setScale(2, RoundingMode.UNNECESSARY);
        }
        return new Plan(couponAmount.add(pointsAmount), couponId, couponAmount, points, pointsAmount);
    }

    @Override
    @Transactional
    public void reserve(UUID orderId, UUID customerId, Plan plan) {
        UUID store = StoreContext.require();
        if (plan.couponId() != null)
            jdbc.sql("INSERT INTO coupon_redemptions(id, store_id, coupon_id, customer_id, order_id, amount, status, created_at, updated_at) VALUES (:id,:s,:c,:cu,:o,:a,'RESERVED',:now,:now)")
                    .param("id", UUID.randomUUID()).param("s", store).param("c", plan.couponId()).param("cu", customerId).param("o", orderId).param("a", plan.couponAmount())
                    .param("now", Timestamp.from(clock.instant())).update();
        if (plan.points() > 0) change(store, customerId, "REDEEM", -plan.points(), orderId, "points used at checkout", null);
    }

    // ------------------------------------------------------------------ order lifecycle
    /** Runs inside the order's own transaction, so an order change and its promotion effect commit or fail together. */
    @TransactionalEventListener(phase = TransactionPhase.BEFORE_COMMIT)
    public void on(OrderStatusChanged e) {
        UUID store = e.storeId();
        switch (e.to()) {
            case CONFIRMED -> jdbc.sql("UPDATE coupon_redemptions SET status='CONFIRMED' WHERE store_id=:s AND order_id=:o AND status='RESERVED'").param("s", store).param("o", e.orderId()).update();
            case CANCELLED, EXPIRED -> {
                jdbc.sql("UPDATE coupon_redemptions SET status='RELEASED' WHERE store_id=:s AND order_id=:o AND status IN ('RESERVED','CONFIRMED')").param("s", store).param("o", e.orderId()).update();
                Integer spent = jdbc.sql("SELECT -points FROM loyalty_ledger WHERE store_id=:s AND order_id=:o AND entry_type='REDEEM'").param("s", store).param("o", e.orderId()).query(Integer.class).optional().orElse(null);
                if (spent != null && !ledgerHas(store, e.orderId(), "RESTORE")) change(store, e.customerId(), "RESTORE", spent, e.orderId(), "order " + e.orderNo() + " not completed", null);
            }
            case DELIVERED, COMPLETED -> {
                int earn = e.subtotal().divide(BigDecimal.valueOf(rupeesPerPoint), 0, RoundingMode.DOWN).intValue();
                if (earn > 0 && !ledgerHas(store, e.orderId(), "EARN")) change(store, e.customerId(), "EARN", earn, e.orderId(), "order " + e.orderNo(), null);
            }
            default -> { }
        }
    }

    // ------------------------------------------------------------------ loyalty
    /** Staff correction of a customer's points (a compensating entry, never an edit). */
    @Transactional
    public int adjust(UUID actor, String actorLabel, UUID customerId, int points, String reason) {
        UUID store = StoreContext.require();
        if (points == 0 || Math.abs(points) > 1000) throw ApiException.badRequest("INVALID_POINTS", "Adjustment must be between -1000 and 1000 points, and not zero");
        if (reason == null || reason.trim().length() < 5) throw ApiException.badRequest("REASON_REQUIRED", "A reason of at least 5 characters is required");
        if (jdbc.sql("SELECT count(*) FROM customers WHERE store_id=:s AND id=:c").param("s", store).param("c", customerId).query(Long.class).single() == 0) throw ApiException.notFound("Customer");
        int after;
        try { after = change(store, customerId, "ADJUST", points, null, reason.trim(), actor); }
        catch (org.springframework.dao.DataIntegrityViolationException ex) { throw ApiException.conflict("INSUFFICIENT_POINTS", "The customer does not have that many points"); }
        audit.record(actor, actorLabel, "LOYALTY_ADJUSTED", "customer", customerId.toString(), Map.of("points", points, "reason", reason.trim()));
        return after;
    }

    @Transactional(readOnly = true)
    public int balance(UUID customerId) { return balance(StoreContext.require(), customerId, false); }

    private int balance(UUID store, UUID customerId, boolean lock) {
        return jdbc.sql("SELECT balance FROM loyalty_accounts WHERE store_id=:s AND customer_id=:c" + (lock ? " FOR UPDATE" : "")).param("s", store).param("c", customerId).query(Integer.class).optional().orElse(0);
    }

    private boolean ledgerHas(UUID store, UUID orderId, String type) {
        return jdbc.sql("SELECT count(*) FROM loyalty_ledger WHERE store_id=:s AND order_id=:o AND entry_type=:t").param("s", store).param("o", orderId).param("t", type).query(Long.class).single() > 0;
    }

    /** Applies a signed points change and appends the ledger line. The CHECK (balance >= 0) is the last line of defence against overspending. */
    private int change(UUID store, UUID customerId, String type, int delta, UUID orderId, String reason, UUID actor) {
        jdbc.sql("INSERT INTO loyalty_accounts(store_id, customer_id) VALUES (:s,:c) ON CONFLICT DO NOTHING").param("s", store).param("c", customerId).update();
        int after = jdbc.sql("UPDATE loyalty_accounts SET balance = balance + :d, lifetime_earned = lifetime_earned + :e, updated_at = :now WHERE store_id=:s AND customer_id=:c RETURNING balance")
                .param("d", delta).param("e", type.equals("EARN") ? delta : 0).param("now", Timestamp.from(clock.instant())).param("s", store).param("c", customerId).query(Integer.class).single();
        jdbc.sql("INSERT INTO loyalty_ledger(id, store_id, customer_id, entry_type, points, balance_after, order_id, reason, created_by, created_at) VALUES (:id,:s,:c,:t,:p,:b,:o,:r,:u,:now)")
                .param("id", UUID.randomUUID()).param("s", store).param("c", customerId).param("t", type).param("p", delta).param("b", after).param("o", orderId).param("r", reason)
                .param("u", actor).param("now", Timestamp.from(clock.instant())).update();
        return after;
    }

    // ------------------------------------------------------------------ helpers
    private java.util.Optional<Coupon> find(UUID store, String code, boolean lock) {
        if (!CODE.matcher(code).matches()) return java.util.Optional.empty();
        return jdbc.sql("SELECT id, kind, value, min_order, max_discount, valid_from, valid_to, total_limit, per_customer_limit, first_order_only, active FROM coupons WHERE store_id=:s AND code=:c" + (lock ? " FOR UPDATE" : ""))
                .param("s", store).param("c", code)
                .query((rs, i) -> new Coupon((UUID) rs.getObject(1), rs.getString(2), rs.getBigDecimal(3), rs.getBigDecimal(4), rs.getBigDecimal(5), rs.getTimestamp(6).toInstant(), rs.getTimestamp(7).toInstant(),
                        (Integer) rs.getObject(8), rs.getInt(9), rs.getBoolean(10), rs.getBoolean(11))).optional();
    }

    private long used(UUID store, UUID couponId, UUID customerId) {
        var q = jdbc.sql("SELECT count(*) FROM coupon_redemptions WHERE store_id=:s AND coupon_id=:c AND status IN ('RESERVED','CONFIRMED')" + (customerId == null ? "" : " AND customer_id=:cu"))
                .param("s", store).param("c", couponId);
        if (customerId != null) q = q.param("cu", customerId);
        return q.query(Long.class).single();
    }
}
