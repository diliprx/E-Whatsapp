package com.freshmart.orders;

import java.util.EnumSet;
import java.util.Set;

/** Order lifecycle. PENDING_PAYMENT -> CONFIRMED is system-only (payment verification, Phase 4), never a staff click. */
public enum OrderStatus {
    PENDING_PAYMENT, CONFIRMED, PREPARING, READY, OUT_FOR_DELIVERY, DELIVERY_FAILED, DELIVERED, COMPLETED, CANCELLED, EXPIRED;

    public Set<OrderStatus> next() {
        return switch (this) {
            case PENDING_PAYMENT -> EnumSet.of(CONFIRMED, CANCELLED, EXPIRED);
            case CONFIRMED -> EnumSet.of(PREPARING, CANCELLED);
            case PREPARING -> EnumSet.of(READY, CANCELLED);
            case READY -> EnumSet.of(OUT_FOR_DELIVERY, COMPLETED, CANCELLED);
            case OUT_FOR_DELIVERY -> EnumSet.of(DELIVERED, DELIVERY_FAILED);
            case DELIVERY_FAILED -> EnumSet.of(OUT_FOR_DELIVERY, CANCELLED);
            case DELIVERED, COMPLETED, CANCELLED, EXPIRED -> EnumSet.noneOf(OrderStatus.class);
        };
    }

    public boolean terminal() { return next().isEmpty(); }
    /** Stock has been sold (reservation committed) in these states. */
    public boolean stockSold() { return this != PENDING_PAYMENT && this != CANCELLED && this != EXPIRED; }
}
