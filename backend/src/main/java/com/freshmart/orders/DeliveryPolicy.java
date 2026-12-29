package com.freshmart.orders;

import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Optional;

/**
 * Delivery fee by straight-line distance from the shop: free up to {@code freeKm}, then {@code perKm} rupees for every STARTED km beyond that, and no delivery
 * beyond {@code maxKm}. Straight-line (haversine) distance is shorter than the road distance, which the shop accepts for the trial. The customer's device only
 * supplies a coordinate; the distance and the fee are always computed here.
 */
@Component
public class DeliveryPolicy {
    public record Quote(BigDecimal distanceKm, BigDecimal fee, BigDecimal minOrder) {}

    private static final double EARTH_KM = 6371.0088;
    private final DeliveryProperties p;

    public DeliveryPolicy(DeliveryProperties p) { this.p = p; }

    public boolean enabled() { return p.shopLat() != null && p.shopLon() != null; }
    public BigDecimal maxKm() { return p.maxKm(); }
    public BigDecimal freeKm() { return p.freeKm(); }
    public BigDecimal perKm() { return p.perKm(); }

    /** @return empty when the coordinate is invalid or beyond the delivery radius. */
    public Optional<Quote> quote(double lat, double lon) {
        if (!enabled() || !valid(lat, lon)) return Optional.empty();
        BigDecimal d = distanceKm(p.shopLat().doubleValue(), p.shopLon().doubleValue(), lat, lon);
        if (d.compareTo(p.maxKm()) > 0) return Optional.empty();
        return Optional.of(new Quote(d, feeFor(d), p.minOrder()));
    }

    /** True if the point is on the map. A (0,0) pin is what some phones send when they have no fix: refuse it rather than quote a nonsense distance. */
    public static boolean valid(double lat, double lon) {
        return Double.isFinite(lat) && Double.isFinite(lon) && Math.abs(lat) <= 90 && Math.abs(lon) <= 180 && !(lat == 0 && lon == 0);
    }

    BigDecimal feeFor(BigDecimal distanceKm) {
        BigDecimal over = distanceKm.subtract(p.freeKm());
        if (over.signum() <= 0) return BigDecimal.ZERO.setScale(2);
        return over.setScale(0, RoundingMode.CEILING).multiply(p.perKm()).setScale(2, RoundingMode.HALF_UP);
    }

    /** Distance rounded to 0.01 km (half up) BEFORE the fee is applied, so what the customer is told is exactly what is charged. */
    static BigDecimal distanceKm(double lat1, double lon1, double lat2, double lon2) {
        double dLat = Math.toRadians(lat2 - lat1), dLon = Math.toRadians(lon2 - lon1);
        double a = Math.sin(dLat / 2) * Math.sin(dLat / 2) + Math.cos(Math.toRadians(lat1)) * Math.cos(Math.toRadians(lat2)) * Math.sin(dLon / 2) * Math.sin(dLon / 2);
        double km = 2 * EARTH_KM * Math.asin(Math.min(1, Math.sqrt(a)));
        return BigDecimal.valueOf(km).setScale(2, RoundingMode.HALF_UP);
    }
}
