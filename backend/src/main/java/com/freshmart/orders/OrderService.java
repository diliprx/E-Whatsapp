package com.freshmart.orders;

import com.freshmart.audit.AuditService;
import com.freshmart.catalogue.Quantity;
import com.freshmart.catalogue.UnitType;
import com.freshmart.common.ApiException;
import com.freshmart.common.Hashing;
import com.freshmart.customer.CustomerService;
import com.freshmart.identity.AdminPrincipal;
import com.freshmart.inventory.ReservationService;
import com.freshmart.security.FieldCipher;
import com.freshmart.store.StoreContext;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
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
 * Checkout and the order state machine. Prices come ONLY from the server-side catalogue at checkout and are frozen
 * into immutable order_items; every status change is a compare-and-set, so a transition (and its stock side effect)
 * happens exactly once even under races.
 */
@Service
public class OrderService {
    public record ItemView(UUID productId, String sku, String name, BigDecimal quantityBase, String baseUnit, BigDecimal unitPrice, BigDecimal lineTotal, BigDecimal lineTax) {}
    public record OrderView(UUID id, String orderNo, UUID customerId, OrderStatus status, String fulfilmentType, BigDecimal subtotal, BigDecimal taxIncluded,
                            BigDecimal deliveryFee, BigDecimal total, Instant expiresAt, UUID assignedTo, boolean refundRequired, String deliveryAddress,
                            List<ItemView> items, BigDecimal discountTotal) {}
    public record Summary(UUID id, String orderNo, OrderStatus status, String fulfilmentType, BigDecimal total, Instant createdAt) {}

    private final JdbcClient jdbc;
    private final CartService carts;
    private final CustomerService customers;
    private final DeliveryZoneService zones;
    private final DeliveryPolicy deliveryPolicy;
    private final ReservationService reservations;
    private final FieldCipher cipher;
    private final AuditService audit;
    private final Clock clock;
    private final int paymentWindowMinutes;
    private final ApplicationEventPublisher events;
    private final DiscountPolicy discounts;

    public OrderService(JdbcClient jdbc, CartService carts, CustomerService customers, DeliveryZoneService zones, DeliveryPolicy deliveryPolicy, ReservationService reservations,
                        FieldCipher cipher, AuditService audit, Clock clock, ApplicationEventPublisher events, DiscountPolicy discounts, @Value("${app.commerce.payment-window-minutes:30}") int paymentWindowMinutes) {
        this.events = events; this.discounts = discounts;
        this.jdbc = jdbc; this.carts = carts; this.customers = customers; this.zones = zones; this.deliveryPolicy = deliveryPolicy; this.reservations = reservations;
        this.cipher = cipher; this.audit = audit; this.clock = clock; this.paymentWindowMinutes = Math.max(5, Math.min(paymentWindowMinutes, 240));
    }

    // ------------------------------------------------------------------ checkout
    @Transactional
    public OrderView checkout(UUID customerId, String fulfilment, UUID addressId, String idempotencyKey) { return checkout(customerId, fulfilment, addressId, idempotencyKey, null, false); }

    /** @param couponCode optional coupon; @param redeemPoints use loyalty points. Amounts are decided here on the server, never taken from the caller. */
    @Transactional
    public OrderView checkout(UUID customerId, String fulfilment, UUID addressId, String idempotencyKey, String couponCode, boolean redeemPoints) {
        UUID store = StoreContext.require();
        if (idempotencyKey == null || idempotencyKey.length() < 8 || idempotencyKey.length() > 100) throw ApiException.badRequest("IDEMPOTENCY_KEY_REQUIRED", "An idempotency key of 8-100 characters is required");
        if (!"PICKUP".equals(fulfilment) && !"DELIVERY".equals(fulfilment)) throw ApiException.badRequest("INVALID_FULFILMENT", "Fulfilment must be PICKUP or DELIVERY");

        var prior = jdbc.sql("SELECT id, customer_id FROM orders WHERE store_id=:s AND idempotency_key=:k").param("s", store).param("k", idempotencyKey)
                .query((rs, i) -> Map.entry((UUID) rs.getObject(1), (UUID) rs.getObject(2))).optional();
        if (prior.isPresent()) {
            if (!prior.get().getValue().equals(customerId)) throw ApiException.conflict("IDEMPOTENCY_KEY_REUSED", "Idempotency key already used");
            return load(store, prior.get().getKey(), true);
        }
        customers.requireActive(store, customerId);
        // Serialise concurrent checkouts of the same cart.
        if (jdbc.sql("SELECT id FROM carts WHERE store_id=:s AND customer_id=:c FOR UPDATE").param("s", store).param("c", customerId).query(UUID.class).optional().isEmpty())
            throw ApiException.badRequest("EMPTY_CART", "Cart is empty");
        var lines = carts.lines(store, customerId);

        CustomerService.Address address = null;
        PricingEngine.Delivery delivery = PricingEngine.Delivery.PICKUP;
        UUID zoneId = null;
        BigDecimal distanceKm = null;
        if (fulfilment.equals("DELIVERY")) {
            if (addressId == null) throw ApiException.badRequest("ADDRESS_REQUIRED", "A delivery address is required");
            address = customers.address(customerId, addressId);
            if (address.geo() != null) {                                              // pinned location: fee comes from the measured distance, computed here
                var q = deliveryPolicy.quote(address.geo().lat(), address.geo().lon())
                        .orElseThrow(() -> ApiException.conflict("NOT_DELIVERABLE", "Sorry, that location is outside our delivery area. You can pick the order up from the shop instead."));
                delivery = new PricingEngine.Delivery(q.fee(), q.minOrder(), null);
                distanceKm = q.distanceKm();
            } else {
                var zone = zones.forPincode(store, address.pincode()).orElseThrow(() -> ApiException.conflict("NOT_DELIVERABLE", "We do not deliver to this pincode"));
                delivery = new PricingEngine.Delivery(zone.fee(), zone.minOrder(), zone.freeAbove());
                zoneId = zone.id();
            }
        }
        var undiscounted = PricingEngine.price(lines, delivery);                    // validates minimum order, tax set-up, totals
        var plan = discounts.plan(new DiscountPolicy.Request(customerId, couponCode, redeemPoints, undiscounted.subtotal(), paidOrderCount(store, customerId) > 0), true);
        var priced = plan.discount().signum() == 0 ? undiscounted : PricingEngine.price(lines, delivery, plan.discount());

        UUID orderId = UUID.randomUUID();
        long seq = jdbc.sql("""
                INSERT INTO store_counters(store_id, name, value) VALUES (:s,'order',1)
                ON CONFLICT (store_id, name) DO UPDATE SET value = store_counters.value + 1 RETURNING value""").param("s", store).query(Long.class).single();
        String orderNo = String.format("FM-%06d", seq);
        Instant now = clock.instant();
        try {
            jdbc.sql("""
                    INSERT INTO orders(id, store_id, order_no, customer_id, status, fulfilment_type, address_enc, delivery_pincode, zone_id,
                                       subtotal, tax_included, delivery_fee, total, discount_total, idempotency_key, expires_at, created_at, updated_at, delivery_distance_km)
                    VALUES (:id,:s,:no,:c,'PENDING_PAYMENT',:f,:ae,:pin,:z,:sub,:tax,:fee,:tot,:disc,:k,:exp,:now,:now,:dist)""")
                    .param("id", orderId).param("s", store).param("no", orderNo).param("c", customerId).param("f", fulfilment)
                    .param("ae", address == null ? null : cipher.encrypt(address.address(), "order.address:" + orderId))
                    .param("pin", address == null ? null : address.pincode()).param("z", zoneId)
                    .param("sub", priced.subtotal()).param("tax", priced.taxIncluded()).param("fee", priced.deliveryFee()).param("tot", priced.total()).param("disc", priced.discount())
                    .param("dist", distanceKm).param("k", idempotencyKey).param("exp", Timestamp.from(now.plus(Duration.ofMinutes(paymentWindowMinutes)))).param("now", Timestamp.from(now)).update();
        } catch (DuplicateKeyException e) {
            throw ApiException.conflict("DUPLICATE_REQUEST", "This checkout is already being processed; retry to fetch the order");
        }
        for (var pl : priced.lines()) {
            var l = pl.line();
            // Throws INSUFFICIENT_STOCK -> whole checkout (order row, earlier reservations, counter) rolls back.
            var res = reservations.reserve(l.productId(), Quantity.ofBase(l.qtyBase(), UnitType.valueOf(l.unitType())), "order:" + orderId,
                    Duration.ofMinutes(paymentWindowMinutes + 5), "o-" + HexFormat.of().formatHex(Hashing.sha256(idempotencyKey + l.productId())).substring(0, 32));
            jdbc.sql("""
                    INSERT INTO order_items(id, store_id, order_id, product_id, sku, name, unit_type, quantity, price_unit_qty, unit_price, line_total,
                                            tax_class, gst_rate, hsn_code, line_tax, line_discount, reservation_id)
                    VALUES (:id,:s,:o,:p,:sku,:n,:ut,:q,:puq,:up,:lt,:tc,:gst,:hsn,:ltax,:ldisc,:r)""")
                    .param("id", UUID.randomUUID()).param("s", store).param("o", orderId).param("p", l.productId()).param("sku", l.sku()).param("n", l.name())
                    .param("ut", l.unitType()).param("q", l.qtyBase()).param("puq", l.priceUnitQty()).param("up", l.unitPrice()).param("lt", pl.lineTotal())
                    .param("tc", l.taxClass()).param("gst", l.gstRate()).param("hsn", l.hsnCode()).param("ltax", pl.lineTax()).param("ldisc", pl.lineDiscount()).param("r", res.id()).update();
        }
        discounts.reserve(orderId, customerId, plan);
        jdbc.sql("DELETE FROM cart_items WHERE store_id=:s AND cart_id IN (SELECT id FROM carts WHERE store_id=:s AND customer_id=:c)").param("s", store).param("c", customerId).update();
        history(store, orderId, null, OrderStatus.PENDING_PAYMENT, "customer:" + customerId, null);
        audit.record(null, "customer:" + customerId, "ORDER_CREATED", "order", orderId.toString(), Map.of("orderNo", orderNo, "total", priced.total(), "discount", priced.discount(), "fulfilment", fulfilment));
        return load(store, orderId, true);
    }

    // ------------------------------------------------------------------ system transitions
    /** Called ONLY by payment verification (Phase 4) after staff-verified payment. Commits the reserved stock as a sale. */
    @Transactional
    public void confirmPayment(UUID orderId, String paymentRef) {
        UUID store = StoreContext.require();
        if (!cas(store, orderId, OrderStatus.PENDING_PAYMENT, OrderStatus.CONFIRMED)) throw ApiException.conflict("ORDER_NOT_PAYABLE", "Order is not awaiting payment");
        jdbc.sql("UPDATE orders SET payment_ref=:r WHERE id=:id AND store_id=:s").param("r", paymentRef).param("id", orderId).param("s", store).update();
        String no = jdbc.sql("SELECT order_no FROM orders WHERE id=:id AND store_id=:s").param("id", orderId).param("s", store).query(String.class).single();
        for (UUID r : reservationIds(store, orderId)) reservations.commit(r, no);     // expired reservation => exception => whole confirm rolls back
        history(store, orderId, OrderStatus.PENDING_PAYMENT, OrderStatus.CONFIRMED, "system", "payment verified");
        audit.record(null, "system", "ORDER_CONFIRMED", "order", orderId.toString(), Map.of("paymentRef", String.valueOf(paymentRef)));
    }

    /** Keeps an unpaid order and its stock alive while staff verify a submitted payment. Extends only, never shortens. */
    @Transactional
    public void extendPaymentWindow(UUID orderId, Instant until) {
        UUID store = StoreContext.require();
        if (jdbc.sql("UPDATE orders SET expires_at=:u WHERE id=:id AND store_id=:s AND status='PENDING_PAYMENT' AND expires_at < :u")
                .param("u", Timestamp.from(until)).param("id", orderId).param("s", store).update() == 0) return;
        for (UUID r : reservationIds(store, orderId)) reservations.extend(r, until);
    }

    /** Expires unpaid orders and frees their stock. Safe to run concurrently and repeatedly. */
    @Transactional
    public int expireDue(int batch) {
        UUID store = StoreContext.require();
        int n = 0;
        for (UUID id : jdbc.sql("SELECT id FROM orders WHERE store_id=:s AND status='PENDING_PAYMENT' AND expires_at <= :now ORDER BY expires_at LIMIT :l FOR UPDATE SKIP LOCKED")
                .param("s", store).param("now", Timestamp.from(clock.instant())).param("l", batch).query(UUID.class).list()) {
            if (!cas(store, id, OrderStatus.PENDING_PAYMENT, OrderStatus.EXPIRED)) continue;
            for (UUID r : reservationIds(store, id)) reservations.release(r, "order expired");
            history(store, id, OrderStatus.PENDING_PAYMENT, OrderStatus.EXPIRED, "system", "payment window elapsed");
            n++;
        }
        return n;
    }

    // ------------------------------------------------------------------ cancellation
    @Transactional
    public void cancelByCustomer(UUID customerId, UUID orderId) {
        UUID store = StoreContext.require();
        var o = row(store, orderId);
        if (!o.customerId().equals(customerId)) throw ApiException.notFound("Order");
        if (o.status() != OrderStatus.PENDING_PAYMENT) throw ApiException.conflict("CANCEL_NOT_ALLOWED", "Only unpaid orders can be cancelled here; contact the shop");
        cancel(store, o, "customer:" + customerId, "cancelled by customer");
    }

    @Transactional
    public void cancel(AdminPrincipal p, UUID orderId, String reason) {
        if (reason == null || reason.isBlank() || reason.length() > 300) throw ApiException.badRequest("REASON_REQUIRED", "A reason (max 300 characters) is required");
        UUID store = p.storeId();
        cancel(store, row(store, orderId), "staff:" + p.userId(), reason.trim());
        audit.record(p.userId(), p.email(), "ORDER_CANCELLED", "order", orderId.toString(), Map.of("reason", reason.trim()));
    }

    private void cancel(UUID store, Row o, String actor, String reason) {
        if (!EnumSet.of(OrderStatus.PENDING_PAYMENT, OrderStatus.CONFIRMED, OrderStatus.PREPARING, OrderStatus.READY, OrderStatus.DELIVERY_FAILED).contains(o.status()))
            throw ApiException.conflict("CANCEL_NOT_ALLOWED", "Order cannot be cancelled in state " + o.status());
        if (!cas(store, o.id(), o.status(), OrderStatus.CANCELLED)) throw ApiException.conflict("ORDER_CHANGED", "Order changed; reload and retry");
        jdbc.sql("UPDATE orders SET cancel_reason=:r WHERE id=:id AND store_id=:s").param("r", reason).param("id", o.id()).param("s", store).update();
        if (o.status() == OrderStatus.PENDING_PAYMENT) {
            for (UUID r : reservationIds(store, o.id())) reservations.release(r, "order cancelled");
        } else {                                   // stock was sold and money was received: return stock, flag refund for Phase 4 workflow
            jdbc.sql("SELECT product_id, quantity FROM order_items WHERE store_id=:s AND order_id=:o ORDER BY product_id").param("s", store).param("o", o.id())
                    .query((rs, i) -> Map.entry((UUID) rs.getObject(1), rs.getBigDecimal(2))).list()
                    .forEach(e -> reservations.restock(e.getKey(), e.getValue(), o.orderNo()));
            jdbc.sql("UPDATE orders SET refund_required=true WHERE id=:id AND store_id=:s").param("id", o.id()).param("s", store).update();
        }
        history(store, o.id(), o.status(), OrderStatus.CANCELLED, actor, reason);
    }

    // ------------------------------------------------------------------ staff fulfilment
    @Transactional
    public void advance(AdminPrincipal p, UUID orderId, OrderStatus to) {
        var o = row(p.storeId(), orderId);
        if (EnumSet.of(OrderStatus.PENDING_PAYMENT, OrderStatus.CONFIRMED, OrderStatus.EXPIRED, OrderStatus.CANCELLED).contains(to))
            throw ApiException.badRequest("TRANSITION_NOT_ALLOWED", "Use the payment or cancel flow for " + to);
        move(p, o, to, null);
    }

    /** Delivery staff can only touch deliveries assigned to them. */
    @Transactional
    public void deliveryUpdate(AdminPrincipal p, UUID orderId, OrderStatus to, String note) {
        var o = row(p.storeId(), orderId);
        if (!p.userId().equals(o.assignedTo())) throw ApiException.notFound("Order");
        if (!EnumSet.of(OrderStatus.OUT_FOR_DELIVERY, OrderStatus.DELIVERED, OrderStatus.DELIVERY_FAILED).contains(to)) throw ApiException.badRequest("TRANSITION_NOT_ALLOWED", "Not allowed for delivery staff");
        move(p, o, to, note);
    }

    private void move(AdminPrincipal p, Row o, OrderStatus to, String note) {
        if (!o.status().next().contains(to)) throw ApiException.conflict("ILLEGAL_TRANSITION", o.status() + " cannot move to " + to);
        boolean delivery = o.fulfilment().equals("DELIVERY");
        if (to == OrderStatus.OUT_FOR_DELIVERY && (!delivery || o.assignedTo() == null)) throw ApiException.conflict("DELIVERY_NOT_ASSIGNED", "Only assigned delivery orders can go out for delivery");
        if (to == OrderStatus.DELIVERED && !delivery) throw ApiException.conflict("ILLEGAL_TRANSITION", "Pickup orders complete, they are not delivered");
        if (to == OrderStatus.COMPLETED && delivery) throw ApiException.conflict("ILLEGAL_TRANSITION", "Delivery orders must be delivered");
        if (!cas(p.storeId(), o.id(), o.status(), to)) throw ApiException.conflict("ORDER_CHANGED", "Order changed; reload and retry");
        history(p.storeId(), o.id(), o.status(), to, "staff:" + p.userId(), note);
        audit.record(p.userId(), p.email(), "ORDER_STATUS_" + to, "order", o.id().toString(), Map.of("from", o.status().name()));
    }

    @Transactional
    public void assign(AdminPrincipal p, UUID orderId, UUID deliveryUserId) {
        var o = row(p.storeId(), orderId);
        if (!o.fulfilment().equals("DELIVERY") || o.status().terminal()) throw ApiException.conflict("ASSIGN_NOT_ALLOWED", "Only open delivery orders can be assigned");
        boolean ok = jdbc.sql("""
                SELECT count(*) FROM user_roles ur JOIN roles r ON r.id = ur.role_id JOIN users u ON u.id = ur.user_id AND u.store_id = ur.store_id
                WHERE ur.store_id=:s AND ur.user_id=:u AND r.code='DELIVERY_STAFF' AND u.status='ACTIVE'""").param("s", p.storeId()).param("u", deliveryUserId).query(Long.class).single() > 0;
        if (!ok) throw ApiException.badRequest("NOT_DELIVERY_STAFF", "User is not an active delivery staff member");
        jdbc.sql("UPDATE orders SET assigned_to=:u, version=version+1 WHERE id=:id AND store_id=:s").param("u", deliveryUserId).param("id", orderId).param("s", p.storeId()).update();
        history(p.storeId(), orderId, o.status(), o.status(), "staff:" + p.userId(), "assigned delivery");
        audit.record(p.userId(), p.email(), "ORDER_ASSIGNED", "order", orderId.toString(), Map.of("assignee", deliveryUserId.toString()));
    }

    // ------------------------------------------------------------------ reads
    @Transactional(readOnly = true)
    public OrderView get(UUID store, UUID orderId) { return load(store, orderId, true); }

    @Transactional(readOnly = true)
    public List<Summary> list(UUID store, OrderStatus status, UUID assignedTo, int page, int size) {
        int sz = Math.max(1, Math.min(size, 100));
        return jdbc.sql("""
                SELECT id, order_no, status, fulfilment_type, total, created_at FROM orders
                WHERE store_id=:s AND (CAST(:st AS text) IS NULL OR status=:st) AND (CAST(:a AS uuid) IS NULL OR assigned_to=:a)
                ORDER BY created_at DESC, id LIMIT :l OFFSET :o""")
                .param("s", store).param("st", status == null ? null : status.name()).param("a", assignedTo).param("l", sz).param("o", Math.max(0, page) * sz)
                .query((rs, i) -> new Summary((UUID) rs.getObject(1), rs.getString(2), OrderStatus.valueOf(rs.getString(3)), rs.getString(4), rs.getBigDecimal(5), rs.getTimestamp(6).toInstant())).list();
    }

    // ------------------------------------------------------------------ helpers
    private record Row(UUID id, String orderNo, UUID customerId, OrderStatus status, String fulfilment, UUID assignedTo) {}

    private Row row(UUID store, UUID id) {
        return jdbc.sql("SELECT id, order_no, customer_id, status, fulfilment_type, assigned_to FROM orders WHERE id=:id AND store_id=:s FOR UPDATE").param("id", id).param("s", store)
                .query((rs, i) -> new Row((UUID) rs.getObject(1), rs.getString(2), (UUID) rs.getObject(3), OrderStatus.valueOf(rs.getString(4)), rs.getString(5), (UUID) rs.getObject(6)))
                .optional().orElseThrow(() -> ApiException.notFound("Order"));
    }

    private boolean cas(UUID store, UUID id, OrderStatus from, OrderStatus to) {
        if (!from.next().contains(to)) throw new IllegalStateException("Illegal transition " + from + " -> " + to);
        return jdbc.sql("UPDATE orders SET status=:to, version=version+1 WHERE id=:id AND store_id=:s AND status=:from")
                .param("to", to.name()).param("id", id).param("s", store).param("from", from.name()).update() == 1;
    }

    private List<UUID> reservationIds(UUID store, UUID orderId) {
        return jdbc.sql("SELECT reservation_id FROM order_items WHERE store_id=:s AND order_id=:o AND reservation_id IS NOT NULL ORDER BY reservation_id").param("s", store).param("o", orderId).query(UUID.class).list();
    }

    private void history(UUID store, UUID orderId, OrderStatus from, OrderStatus to, String actor, String note) {
        jdbc.sql("INSERT INTO order_status_history(id, store_id, order_id, from_status, to_status, actor, note, created_at) VALUES (:id,:s,:o,:f,:t,:a,:n,:now)")
                .param("id", UUID.randomUUID()).param("s", store).param("o", orderId).param("f", from == null ? null : from.name()).param("t", to.name())
                .param("a", actor).param("n", note).param("now", Timestamp.from(clock.instant())).update();
        if (from != to) {
            var o = jdbc.sql("SELECT order_no, customer_id, fulfilment_type, subtotal FROM orders WHERE id=:id AND store_id=:s").param("id", orderId).param("s", store)
                    .query((rs, i) -> new Object[]{rs.getString(1), rs.getString(2), rs.getString(3), rs.getBigDecimal(4)}).single();
            events.publishEvent(new OrderStatusChanged(store, orderId, (String) o[0], UUID.fromString((String) o[1]), from, to, (String) o[2], (BigDecimal) o[3]));
        }
    }

    /** A customer's recent orders (newest first) for the chat channel. */
    @Transactional(readOnly = true)
    public List<Summary> recentForCustomer(UUID customerId, int limit) {
        UUID store = StoreContext.require();
        return jdbc.sql("SELECT id, order_no, status, fulfilment_type, total, created_at FROM orders WHERE store_id=:s AND customer_id=:c ORDER BY created_at DESC, id LIMIT :l")
                .param("s", store).param("c", customerId).param("l", Math.max(1, Math.min(limit, 20)))
                .query((rs, i) -> new Summary((UUID) rs.getObject(1), rs.getString(2), OrderStatus.valueOf(rs.getString(3)), rs.getString(4), rs.getBigDecimal(5), rs.getTimestamp(6).toInstant())).list();
    }

    @Transactional(readOnly = true)
    public long openUnpaidCount(UUID customerId) {
        return jdbc.sql("SELECT count(*) FROM orders WHERE store_id=:s AND customer_id=:c AND status='PENDING_PAYMENT'").param("s", StoreContext.require()).param("c", customerId).query(Long.class).single();
    }

    private OrderView load(UUID store, UUID id, boolean withAddress) {
        var items = jdbc.sql("SELECT product_id, sku, name, unit_type, quantity, unit_price, line_total, line_tax FROM order_items WHERE store_id=:s AND order_id=:o ORDER BY name, id")
                .param("s", store).param("o", id).query((rs, i) -> new ItemView((UUID) rs.getObject(1), rs.getString(2), rs.getString(3), rs.getBigDecimal(5),
                        UnitType.valueOf(rs.getString(4)).baseUnit(), rs.getBigDecimal(6), rs.getBigDecimal(7), rs.getBigDecimal(8))).list();
        return jdbc.sql("""
                SELECT id, order_no, customer_id, status, fulfilment_type, subtotal, tax_included, delivery_fee, total, expires_at, assigned_to, refund_required, address_enc, discount_total
                FROM orders WHERE id=:id AND store_id=:s""").param("id", id).param("s", store)
                .query((rs, i) -> new OrderView((UUID) rs.getObject(1), rs.getString(2), (UUID) rs.getObject(3), OrderStatus.valueOf(rs.getString(4)), rs.getString(5),
                        rs.getBigDecimal(6), rs.getBigDecimal(7), rs.getBigDecimal(8), rs.getBigDecimal(9), rs.getTimestamp(10).toInstant(), (UUID) rs.getObject(11),
                        rs.getBoolean(12), withAddress && rs.getString(13) != null ? (com.freshmart.security.FieldCipher.isErased(rs.getString(13)) ? "(address erased on the customer's request)" : cipher.decrypt(rs.getString(13), "order.address:" + id)) : null, items, rs.getBigDecimal(14)))
                .optional().orElseThrow(() -> ApiException.notFound("Order"));
    }

    /** Orders the customer has actually paid for (used for "first order" offers). */
    @Transactional(readOnly = true)
    long paidOrderCount(UUID store, UUID customerId) {
        return jdbc.sql("SELECT count(*) FROM orders WHERE store_id=:s AND customer_id=:c AND status IN ('CONFIRMED','PREPARING','READY','OUT_FOR_DELIVERY','DELIVERY_FAILED','DELIVERED','COMPLETED')")
                .param("s", store).param("c", customerId).query(Long.class).single();
    }
}
