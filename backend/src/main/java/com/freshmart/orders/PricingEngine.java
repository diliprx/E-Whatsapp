package com.freshmart.orders;

import com.freshmart.common.ApiException;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Pure, deterministic pricing. No I/O, no clock, no floating point, no client input.
 * <ul>
 *   <li>Line total = unitPrice x baseQuantity / priceUnitQty, rounded HALF_UP to 2 dp ONCE per line.</li>
 *   <li>Shelf prices are GST-INCLUSIVE (assumption pending accountant sign-off, see COMPLIANCE_REGISTER);
 *       included tax = lineTotal x rate / (100 + rate), HALF_UP, informational and never added on top.</li>
 *   <li>Subtotal = sum of rounded lines. Total = subtotal + delivery fee. No further rounding.</li>
 * </ul>
 */
public final class PricingEngine {
    private PricingEngine() {}

    public record Line(UUID productId, String sku, String name, String unitType, BigDecimal priceUnitQty, BigDecimal unitPrice,
                       String taxClass, BigDecimal gstRate, String hsnCode, BigDecimal qtyBase) {}
    public record PricedLine(Line line, BigDecimal lineTotal, BigDecimal lineTax) {}
    public record Delivery(BigDecimal fee, BigDecimal minOrder, BigDecimal freeAbove) {
        public static final Delivery PICKUP = new Delivery(BigDecimal.ZERO, BigDecimal.ZERO, null);
    }
    public record Priced(List<PricedLine> lines, BigDecimal subtotal, BigDecimal taxIncluded, BigDecimal deliveryFee, BigDecimal total) {}

    private static final BigDecimal HUNDRED = new BigDecimal("100");

    public static Priced price(List<Line> lines, Delivery delivery) {
        if (lines == null || lines.isEmpty()) throw ApiException.badRequest("EMPTY_CART", "Cart is empty");
        List<PricedLine> out = new ArrayList<>();
        BigDecimal subtotal = BigDecimal.ZERO, tax = BigDecimal.ZERO;
        for (Line l : lines) {
            if (l.qtyBase().signum() <= 0 || l.unitPrice().signum() < 0 || l.priceUnitQty().signum() <= 0)
                throw ApiException.badRequest("INVALID_LINE", "Invalid line");
            BigDecimal lineTotal = l.unitPrice().multiply(l.qtyBase()).divide(l.priceUnitQty(), 2, RoundingMode.HALF_UP);
            BigDecimal lineTax = BigDecimal.ZERO.setScale(2);
            switch (l.taxClass()) {
                case "TAXABLE" -> lineTax = lineTotal.multiply(l.gstRate()).divide(HUNDRED.add(l.gstRate()), 2, RoundingMode.HALF_UP);
                case "EXEMPT" -> { }
                default -> throw ApiException.conflict("TAX_NOT_CONFIGURED", l.name() + " has no tax classification; it cannot be sold yet");
            }
            out.add(new PricedLine(l, lineTotal, lineTax));
            subtotal = subtotal.add(lineTotal);
            tax = tax.add(lineTax);
        }
        if (subtotal.compareTo(delivery.minOrder()) < 0)
            throw ApiException.conflict("BELOW_MINIMUM_ORDER", "Minimum order value is " + delivery.minOrder().toPlainString());
        BigDecimal fee = delivery.freeAbove() != null && subtotal.compareTo(delivery.freeAbove()) >= 0 ? BigDecimal.ZERO.setScale(2) : delivery.fee().setScale(2);
        BigDecimal total = subtotal.add(fee);
        if (total.signum() <= 0) throw ApiException.badRequest("INVALID_TOTAL", "Order total must be greater than zero");
        return new Priced(List.copyOf(out), subtotal.setScale(2), tax.setScale(2), fee, total.setScale(2));
    }
}
