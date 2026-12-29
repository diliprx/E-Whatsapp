package com.freshmart.orders;

import com.freshmart.common.ApiException;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.*;

/** Golden pricing tests: every expected figure was computed by hand, not by the code under test. */
class PricingEngineTest {
    private static BigDecimal d(String s) { return new BigDecimal(s); }

    private static PricingEngine.Line weight(String pricePerKg, String grams, String taxClass, String gst) {
        return new PricingEngine.Line(UUID.randomUUID(), "SKU", "Item", "WEIGHT", d("1000"), d(pricePerKg), taxClass, gst == null ? null : d(gst), null, d(grams));
    }
    private static PricingEngine.Line piece(String price, String qty) {
        return new PricingEngine.Line(UUID.randomUUID(), "SKU", "Item", "COUNT", d("1"), d(price), "EXEMPT", null, null, d(qty));
    }
    private static PricingEngine.Priced price(PricingEngine.Delivery dl, PricingEngine.Line... l) { return PricingEngine.price(List.of(l), dl); }

    @Test void wholeAndFractionalWeights() {
        assertThat(price(PricingEngine.Delivery.PICKUP, weight("40.00", "750", "EXEMPT", null)).total()).isEqualByComparingTo("30.00");
        assertThat(price(PricingEngine.Delivery.PICKUP, weight("40.00", "1000", "EXEMPT", null)).total()).isEqualByComparingTo("40.00");
        assertThat(price(PricingEngine.Delivery.PICKUP, weight("40.00", "1", "EXEMPT", null)).total()).isEqualByComparingTo("0.04");   // 0.04 exactly
    }

    @Test void halfUpRoundingOncePerLine() {
        assertThat(price(PricingEngine.Delivery.PICKUP, weight("45.00", "333", "EXEMPT", null)).total()).isEqualByComparingTo("14.99");     // 14.985 -> 14.99
        assertThat(price(PricingEngine.Delivery.PICKUP, weight("99.99", "250", "EXEMPT", null)).total()).isEqualByComparingTo("25.00");     // 24.9975 -> 25.00
        assertThat(price(PricingEngine.Delivery.PICKUP, weight("10.00", "1", "EXEMPT", null)).total()).isEqualByComparingTo("0.01");        // 0.01 exactly
        // two lines each rounding up: 3 x (0.005 -> 0.01) summed from rounded lines, not rounded once at the end
        var p = price(PricingEngine.Delivery.PICKUP, weight("5.00", "1", "EXEMPT", null), weight("5.00", "1", "EXEMPT", null), weight("5.00", "1", "EXEMPT", null));
        assertThat(p.subtotal()).isEqualByComparingTo("0.03");
    }

    @Test void countItems() {
        assertThat(price(PricingEngine.Delivery.PICKUP, piece("12.50", "3")).total()).isEqualByComparingTo("37.50");
        assertThat(price(PricingEngine.Delivery.PICKUP, piece("12.50", "3"), weight("40.00", "750", "EXEMPT", null)).total()).isEqualByComparingTo("67.50");
    }

    @Test void gstIsIncludedInTheShelfPriceNotAddedOnTop() {
        var five = price(PricingEngine.Delivery.PICKUP, weight("105.00", "1000", "TAXABLE", "5"));
        assertThat(five.total()).isEqualByComparingTo("105.00");
        assertThat(five.taxIncluded()).isEqualByComparingTo("5.00");
        var eighteen = price(PricingEngine.Delivery.PICKUP, weight("118.00", "1000", "TAXABLE", "18"));
        assertThat(eighteen.taxIncluded()).isEqualByComparingTo("18.00");
        assertThat(price(PricingEngine.Delivery.PICKUP, weight("14.99", "1000", "TAXABLE", "5")).taxIncluded()).isEqualByComparingTo("0.71");   // 14.99*5/105 = 0.7138
        assertThat(price(PricingEngine.Delivery.PICKUP, weight("40.00", "1000", "EXEMPT", null)).taxIncluded()).isEqualByComparingTo("0.00");
    }

    @Test void deliveryFeeMinimumAndFreeThreshold() {
        var zone = new PricingEngine.Delivery(d("30.00"), d("100.00"), d("500.00"));
        assertThat(price(zone, piece("100.00", "1")).total()).isEqualByComparingTo("130.00");              // at minimum: fee applies
        assertThat(price(zone, piece("499.99", "1")).deliveryFee()).isEqualByComparingTo("30.00");
        assertThat(price(zone, piece("500.00", "1")).deliveryFee()).isEqualByComparingTo("0.00");           // threshold is inclusive
        assertThat(price(zone, piece("500.00", "1")).total()).isEqualByComparingTo("500.00");
        assertThatThrownBy(() -> price(zone, piece("99.99", "1"))).isInstanceOf(ApiException.class).hasMessageContaining("Minimum order");
    }

    @Test void taxUnconfiguredProductsCannotBeSold() {
        var l = new PricingEngine.Line(UUID.randomUUID(), "S", "Dal", "WEIGHT", d("1000"), d("90"), "UNCONFIGURED", null, null, d("1000"));
        assertThatThrownBy(() -> price(PricingEngine.Delivery.PICKUP, l)).isInstanceOf(ApiException.class);
    }

    @Test void emptyAndInvalidLinesRejected() {
        assertThatThrownBy(() -> PricingEngine.price(List.of(), PricingEngine.Delivery.PICKUP)).isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> price(PricingEngine.Delivery.PICKUP, weight("40", "0", "EXEMPT", null))).isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> price(PricingEngine.Delivery.PICKUP, weight("0", "1", "EXEMPT", null))).isInstanceOf(ApiException.class);      // total 0.00 not orderable
    }

    @Test void deterministicAcrossRuns() {
        var l = weight("37.37", "613", "TAXABLE", "12");
        assertThat(price(PricingEngine.Delivery.PICKUP, l).total()).isEqualByComparingTo(price(PricingEngine.Delivery.PICKUP, l).total());
        assertThat(price(PricingEngine.Delivery.PICKUP, l).total()).isEqualByComparingTo("22.91");         // 37.37*0.613 = 22.9078 -> 22.91
        assertThat(price(PricingEngine.Delivery.PICKUP, l).taxIncluded()).isEqualByComparingTo("2.45");    // 22.91*12/112 = 2.4546 -> 2.45
    }
}
