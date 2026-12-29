package com.freshmart.promotion;

import com.freshmart.audit.AuditService;
import com.freshmart.common.ApiException;
import com.freshmart.identity.AdminPrincipal;
import com.freshmart.store.StoreContext;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;

/** Staff side of coupons: create, switch on/off, see usage. Terms of a coupon are frozen once created (a database trigger enforces it). */
@Service
public class PromotionAdminService {
    private static final Pattern CODE = Pattern.compile("^[A-Z0-9]{4,20}$");
    public record NewCoupon(String code, String description, String kind, BigDecimal value, BigDecimal minOrder, BigDecimal maxDiscount, Instant validFrom, Instant validTo,
                            Integer totalLimit, Integer perCustomerLimit, Boolean firstOrderOnly) {}
    public record CouponView(UUID id, String code, String description, String kind, BigDecimal value, BigDecimal minOrder, BigDecimal maxDiscount, Instant validFrom, Instant validTo,
                             Integer totalLimit, int perCustomerLimit, boolean firstOrderOnly, boolean active, long reserved, long confirmed, BigDecimal discountGiven) {}
    public record Redemption(String orderNo, BigDecimal amount, String status, Instant at) {}
    public record LedgerLine(String type, int points, int balanceAfter, String orderNo, String reason, Instant at) {}
    public record LoyaltyView(UUID customerId, int balance, int lifetimeEarned, List<LedgerLine> recent) {}

    private final JdbcClient jdbc;
    private final AuditService audit;
    private final Clock clock;

    public PromotionAdminService(JdbcClient jdbc, AuditService audit, Clock clock) { this.jdbc = jdbc; this.audit = audit; this.clock = clock; }

    @Transactional
    public CouponView create(AdminPrincipal p, NewCoupon n) {
        UUID store = StoreContext.require();
        String code = n.code() == null ? "" : n.code().trim().toUpperCase(Locale.ROOT);
        if (!CODE.matcher(code).matches()) throw ApiException.badRequest("INVALID_CODE", "Code must be 4-20 letters or digits");
        if (n.kind() == null || !(n.kind().equals("PERCENT") || n.kind().equals("FLAT"))) throw ApiException.badRequest("INVALID_KIND", "Kind must be PERCENT or FLAT");
        if (n.value() == null || n.value().signum() <= 0 || n.value().scale() > 2) throw ApiException.badRequest("INVALID_VALUE", "Value must be a positive amount with at most 2 decimals");
        if (n.kind().equals("PERCENT") && n.value().compareTo(new BigDecimal("90")) > 0) throw ApiException.badRequest("INVALID_VALUE", "A percentage coupon cannot exceed 90%");
        if (n.validFrom() == null || n.validTo() == null || !n.validTo().isAfter(n.validFrom())) throw ApiException.badRequest("INVALID_DATES", "The end must be after the start");
        if (!n.validTo().isAfter(clock.instant())) throw ApiException.badRequest("INVALID_DATES", "The coupon would already be over");
        BigDecimal min = n.minOrder() == null ? BigDecimal.ZERO : n.minOrder();
        if (min.signum() < 0 || (n.maxDiscount() != null && n.maxDiscount().signum() <= 0) || (n.totalLimit() != null && n.totalLimit() < 1)) throw ApiException.badRequest("INVALID_LIMITS", "Invalid limits");
        if (n.kind().equals("FLAT") && min.signum() > 0 && n.value().compareTo(min) >= 0) throw ApiException.badRequest("INVALID_VALUE", "A flat discount must be smaller than the minimum order");
        int per = n.perCustomerLimit() == null ? 1 : n.perCustomerLimit();
        if (per < 1 || per > 100) throw ApiException.badRequest("INVALID_LIMITS", "Per-customer limit must be 1-100");
        UUID id = UUID.randomUUID();
        try {
            jdbc.sql("""
                    INSERT INTO coupons(id, store_id, code, description, kind, value, min_order, max_discount, valid_from, valid_to, total_limit, per_customer_limit, first_order_only, created_by, created_at, updated_at)
                    VALUES (:id,:s,:code,:d,:k,:v,:min,:max,:f,:t,:tl,:pl,:fo,:u,:now,:now)""")
                    .param("id", id).param("s", store).param("code", code).param("d", n.description()).param("k", n.kind()).param("v", n.value()).param("min", min).param("max", n.maxDiscount())
                    .param("f", Timestamp.from(n.validFrom())).param("t", Timestamp.from(n.validTo())).param("tl", n.totalLimit()).param("pl", per).param("fo", Boolean.TRUE.equals(n.firstOrderOnly()))
                    .param("u", p.userId()).param("now", Timestamp.from(clock.instant())).update();
        } catch (DuplicateKeyException e) {
            throw ApiException.conflict("DUPLICATE_CODE", "A coupon with this code already exists");
        }
        audit.record(p.userId(), p.email(), "COUPON_CREATED", "coupon", id.toString(), Map.of("code", code, "kind", n.kind(), "value", n.value()));
        return get(id);
    }

    @Transactional
    public CouponView setActive(AdminPrincipal p, UUID id, boolean active) {
        UUID store = StoreContext.require();
        if (jdbc.sql("UPDATE coupons SET active=:a WHERE store_id=:s AND id=:id").param("a", active).param("s", store).param("id", id).update() == 0) throw ApiException.notFound("Coupon");
        audit.record(p.userId(), p.email(), active ? "COUPON_ENABLED" : "COUPON_DISABLED", "coupon", id.toString(), Map.of());
        return get(id);
    }

    @Transactional(readOnly = true)
    public List<CouponView> list() { return query(null); }

    @Transactional(readOnly = true)
    public CouponView get(UUID id) { return query(id).stream().findFirst().orElseThrow(() -> ApiException.notFound("Coupon")); }

    private List<CouponView> query(UUID id) {
        var q = jdbc.sql("""
                SELECT c.id, c.code, c.description, c.kind, c.value, c.min_order, c.max_discount, c.valid_from, c.valid_to, c.total_limit, c.per_customer_limit, c.first_order_only, c.active,
                       count(r.*) FILTER (WHERE r.status='RESERVED'), count(r.*) FILTER (WHERE r.status='CONFIRMED'), coalesce(sum(r.amount) FILTER (WHERE r.status='CONFIRMED'), 0)
                FROM coupons c LEFT JOIN coupon_redemptions r ON r.store_id = c.store_id AND r.coupon_id = c.id
                WHERE c.store_id=:s""" + (id == null ? "" : " AND c.id=:id") + " GROUP BY c.id ORDER BY c.created_at DESC LIMIT 200").param("s", StoreContext.require());
        if (id != null) q = q.param("id", id);
        return q.query((rs, i) -> new CouponView((UUID) rs.getObject(1), rs.getString(2), rs.getString(3), rs.getString(4), rs.getBigDecimal(5), rs.getBigDecimal(6), rs.getBigDecimal(7),
                rs.getTimestamp(8).toInstant(), rs.getTimestamp(9).toInstant(), (Integer) rs.getObject(10), rs.getInt(11), rs.getBoolean(12), rs.getBoolean(13),
                rs.getLong(14), rs.getLong(15), rs.getBigDecimal(16))).list();
    }

    @Transactional(readOnly = true)
    public List<Redemption> redemptions(UUID couponId) {
        return jdbc.sql("SELECT o.order_no, r.amount, r.status, r.created_at FROM coupon_redemptions r JOIN orders o ON o.store_id = r.store_id AND o.id = r.order_id WHERE r.store_id=:s AND r.coupon_id=:c ORDER BY r.created_at DESC LIMIT 200")
                .param("s", StoreContext.require()).param("c", couponId).query((rs, i) -> new Redemption(rs.getString(1), rs.getBigDecimal(2), rs.getString(3), rs.getTimestamp(4).toInstant())).list();
    }

    @Transactional(readOnly = true)
    public LoyaltyView loyalty(UUID customerId) {
        UUID store = StoreContext.require();
        int[] a = jdbc.sql("SELECT balance, lifetime_earned FROM loyalty_accounts WHERE store_id=:s AND customer_id=:c").param("s", store).param("c", customerId)
                .query((rs, i) -> new int[]{rs.getInt(1), rs.getInt(2)}).optional().orElse(new int[]{0, 0});
        var lines = jdbc.sql("SELECT l.entry_type, l.points, l.balance_after, o.order_no, l.reason, l.created_at FROM loyalty_ledger l LEFT JOIN orders o ON o.store_id = l.store_id AND o.id = l.order_id WHERE l.store_id=:s AND l.customer_id=:c ORDER BY l.created_at DESC, l.id DESC LIMIT 50")
                .param("s", store).param("c", customerId).query((rs, i) -> new LedgerLine(rs.getString(1), rs.getInt(2), rs.getInt(3), rs.getString(4), rs.getString(5), rs.getTimestamp(6).toInstant())).list();
        return new LoyaltyView(customerId, a[0], a[1], lines);
    }

    /** Customers who have actively opted in to promotions. Sending campaigns is NOT implemented (needs Meta-approved templates). */
    @Transactional(readOnly = true)
    public long marketingAudience() {
        return jdbc.sql("SELECT count(*) FROM customers WHERE store_id=:s AND marketing_consent AND status='ACTIVE'").param("s", StoreContext.require()).query(Long.class).single();
    }
}
