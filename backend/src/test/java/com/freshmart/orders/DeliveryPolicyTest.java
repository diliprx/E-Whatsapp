package com.freshmart.orders;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;

class DeliveryPolicyTest {
    private static final double LAT = 13.0827, LON = 80.2707;
    private static final double KM_PER_DEG_LAT = 111.1949;
    private final DeliveryPolicy policy = new DeliveryPolicy(new DeliveryProperties(BigDecimal.valueOf(LAT), BigDecimal.valueOf(LON), new BigDecimal("3"), new BigDecimal("10"), new BigDecimal("10"), BigDecimal.ZERO));

    private static BigDecimal km(String v) { return new BigDecimal(v); }
    private double northBy(double km) { return LAT + km / KM_PER_DEG_LAT; }

    @Test void feeIsFreeUpToThreeKmAndTenRupeesForEveryStartedKmAfter() {
        assertThat(policy.feeFor(km("0.00"))).isEqualByComparingTo("0");
        assertThat(policy.feeFor(km("2.99"))).isEqualByComparingTo("0");
        assertThat(policy.feeFor(km("3.00"))).isEqualByComparingTo("0");           // exactly the free distance is still free
        assertThat(policy.feeFor(km("3.01"))).isEqualByComparingTo("10");          // one started km
        assertThat(policy.feeFor(km("4.00"))).isEqualByComparingTo("10");
        assertThat(policy.feeFor(km("4.01"))).isEqualByComparingTo("20");
        assertThat(policy.feeFor(km("5.50"))).isEqualByComparingTo("30");
        assertThat(policy.feeFor(km("10.00"))).isEqualByComparingTo("70");
    }

    @Test void distanceMatchesGeometryWithinAFewMetres() {
        var q = policy.quote(northBy(2.0), LON).orElseThrow();
        assertThat(q.distanceKm()).isBetween(km("1.99"), km("2.01"));
        assertThat(q.fee()).isEqualByComparingTo("0");
        var far = policy.quote(northBy(5.5), LON).orElseThrow();
        assertThat(far.distanceKm()).isBetween(km("5.49"), km("5.51"));
        assertThat(far.fee()).isEqualByComparingTo("30");
    }

    @Test void beyondTheRadiusThereIsNoQuote() {
        assertThat(policy.quote(northBy(9.9), LON)).isPresent();
        assertThat(policy.quote(northBy(10.5), LON)).isEmpty();
        assertThat(policy.quote(northBy(400), LON)).isEmpty();
    }

    @Test void nonsenseCoordinatesAreRefused() {
        assertThat(policy.quote(0, 0)).isEmpty();                                   // "no GPS fix" pin
        assertThat(policy.quote(95, 10)).isEmpty();
        assertThat(policy.quote(10, 181)).isEmpty();
        assertThat(policy.quote(Double.NaN, 10)).isEmpty();
        assertThat(policy.quote(Double.POSITIVE_INFINITY, 10)).isEmpty();
    }

    @Test void withoutShopCoordinatesDistanceDeliveryIsOff() {
        var off = new DeliveryPolicy(new DeliveryProperties(null, null, new BigDecimal("3"), new BigDecimal("10"), new BigDecimal("10"), BigDecimal.ZERO));
        assertThat(off.enabled()).isFalse();
        assertThat(off.quote(13.1, 80.2)).isEmpty();
    }
}
