package com.freshmart.orders;

import com.freshmart.common.ApiException;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.*;

/** Expected figures are worked out by hand. */
class DiscountPricingTest {
    private static BigDecimal d(String s) { return new BigDecimal(s); }
    private static PricingEngine.Line piece(String price, String qty, String taxClass, String gst) {
        return new PricingEngine.Line(UUID.randomUUID(), "SKU", "Item", "COUNT", d("1"), d(price), taxClass, gst == null ? null : d(gst), null, d(qty));
    }

    @Test void discountIsSpreadProportionallyAndTheRemainderGoesToTheLargestLine() {
        // 100.00 + 200.00 + 300.00 = 600.00, discount 100.00 -> 16.67 / 33.33 / 50.00 (shares 16.67+33.33+50.00 = 100.00 exactly)
        var p = PricingEngine.price(List.of(piece("100.00", "1", "EXEMPT", null), piece("200.00", "1", "EXEMPT", null), piece("300.00", "1", "EXEMPT", null)), PricingEngine.Delivery.PICKUP, d("100.00"));
        assertThat(p.lines()).extracting(PricingEngine.PricedLine::lineDiscount).containsExactly(d("16.67"), d("33.33"), d("50.00"));
        assertThat(p.subtotal()).isEqualByComparingTo("500.00");
        assertThat(p.discount()).isEqualByComparingTo("100.00");
        assertThat(p.listSubtotal()).isEqualByComparingTo("600.00");
        assertThat(p.total()).isEqualByComparingTo("500.00");
    }

    @Test void sharesAlwaysAddUpToTheDiscountEvenWhenRoundingWouldDrift() {
        // three equal lines of 10.00, discount 10.00: each 3.33, remainder 0.01 goes to a line -> total exactly 10.00
        var p = PricingEngine.price(List.of(piece("10.00", "1", "EXEMPT", null), piece("10.00", "1", "EXEMPT", null), piece("10.00", "1", "EXEMPT", null)), PricingEngine.Delivery.PICKUP, d("10.00"));
        assertThat(p.lines().stream().map(PricingEngine.PricedLine::lineDiscount).reduce(BigDecimal.ZERO, BigDecimal::add)).isEqualByComparingTo("10.00");
        assertThat(p.subtotal()).isEqualByComparingTo("20.00");
    }

    @Test void gstIsRecomputedOnWhatTheCustomerActuallyPays() {
        // 118.00 incl 18% GST: tax 18.00. After a 18.00 discount the line is 100.00 -> tax 100*18/118 = 15.25
        var p = PricingEngine.price(List.of(piece("118.00", "1", "TAXABLE", "18.00")), PricingEngine.Delivery.PICKUP, d("18.00"));
        assertThat(p.taxIncluded()).isEqualByComparingTo("15.25");
        assertThat(p.subtotal()).isEqualByComparingTo("100.00");
    }

    @Test void minimumOrderAndFreeDeliveryUseTheValueBeforeDiscount() {
        var zone = new PricingEngine.Delivery(d("30.00"), d("200.00"), d("500.00"));
        var p = PricingEngine.price(List.of(piece("100.00", "5", "EXEMPT", null)), zone, d("100.00"));     // list 500.00, pays 400.00
        assertThat(p.deliveryFee()).isEqualByComparingTo("0.00");                                          // free delivery earned on 500.00
        assertThat(p.total()).isEqualByComparingTo("400.00");
        assertThatThrownBy(() -> PricingEngine.price(List.of(piece("100.00", "1", "EXEMPT", null)), zone, d("10.00"))).isInstanceOf(ApiException.class);   // list 100 < minimum 200
    }

    @Test void aDiscountCannotMakeGoodsFreeOrNegative() {
        var one = List.of(piece("100.00", "1", "EXEMPT", null));
        assertThatThrownBy(() -> PricingEngine.price(one, PricingEngine.Delivery.PICKUP, d("100.00"))).isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> PricingEngine.price(one, PricingEngine.Delivery.PICKUP, d("150.00"))).isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> PricingEngine.price(one, PricingEngine.Delivery.PICKUP, d("-1.00"))).isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> PricingEngine.price(one, PricingEngine.Delivery.PICKUP, d("1.005"))).isInstanceOf(ApiException.class);
    }

    @Test void noDiscountGivesTheOriginalPrice() {
        var lines = List.of(piece("12.34", "3", "EXEMPT", null));
        assertThat(PricingEngine.price(lines, PricingEngine.Delivery.PICKUP).total()).isEqualByComparingTo(PricingEngine.price(lines, PricingEngine.Delivery.PICKUP, BigDecimal.ZERO).total());
    }
}
