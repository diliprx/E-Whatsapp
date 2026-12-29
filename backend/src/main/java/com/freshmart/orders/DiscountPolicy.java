package com.freshmart.orders;

import java.math.BigDecimal;
import java.util.UUID;

/**
 * Port the order module uses to ask "what discount applies?" without knowing about coupons or loyalty (they plug in from the promotion module).
 * The policy only returns an AMOUNT; the pricing engine alone decides how it spreads over lines, GST and totals.
 */
public interface DiscountPolicy {
    record Request(UUID customerId, String couponCode, boolean redeemPoints, BigDecimal listSubtotal, boolean hasPaidOrder) {}
    record Plan(BigDecimal discount, UUID couponId, BigDecimal couponAmount, int points, BigDecimal pointsAmount) {
        public static final Plan NONE = new Plan(BigDecimal.ZERO.setScale(2), null, BigDecimal.ZERO.setScale(2), 0, BigDecimal.ZERO.setScale(2));
    }

    /** Validates and prices the discount. With {@code forCheckout} it also locks what it counts so concurrent checkouts cannot exceed limits. Throws ApiException with a customer-safe message. */
    Plan plan(Request request, boolean forCheckout);

    /** Records the reservation in the same transaction as the order insert. */
    void reserve(UUID orderId, UUID customerId, Plan plan);
}
