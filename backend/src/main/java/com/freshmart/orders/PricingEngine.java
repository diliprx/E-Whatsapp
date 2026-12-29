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
    /** lineTotal is what the customer pays for the line (after its share of any discount). */
    public record PricedLine(Line line, BigDecimal lineTotal, BigDecimal lineTax, BigDecimal lineDiscount) {
        public PricedLine(Line line, BigDecimal lineTotal, BigDecimal lineTax) { this(line, lineTotal, lineTax, BigDecimal.ZERO.setScale(2)); }
    }
    public record Delivery(BigDecimal fee, BigDecimal minOrder, BigDecimal freeAbove) {
        public static final Delivery PICKUP = new Delivery(BigDecimal.ZERO, BigDecimal.ZERO, null);
    }
    /** subtotal = goods after discount; listSubtotal = goods before discount (subtotal + discount). */
    public record Priced(List<PricedLine> lines, BigDecimal subtotal, BigDecimal taxIncluded, BigDecimal deliveryFee, BigDecimal total, BigDecimal discount) {
        public Priced(List<PricedLine> lines, BigDecimal subtotal, BigDecimal taxIncluded, BigDecimal deliveryFee, BigDecimal total) { this(lines, subtotal, taxIncluded, deliveryFee, total, BigDecimal.ZERO.setScale(2)); }
        public BigDecimal listSubtotal() { return subtotal.add(discount); }
    }

    private static final BigDecimal HUNDRED = new BigDecimal("100");

    public static Priced price(List<Line> lines, Delivery delivery) { return price(lines, delivery, BigDecimal.ZERO); }

    /**
     * @param discount total discount in rupees (>= 0, strictly below the list subtotal). It is spread over the lines in proportion to their value (each share rounded
     *                 HALF_UP, the rounding remainder goes to the largest line), and GST is recomputed on what is actually paid. Minimum order and free-delivery
     *                 thresholds use the value BEFORE discount.
     */
    public static Priced price(List<Line> lines, Delivery delivery, BigDecimal discount) {
        if (discount == null || discount.signum() < 0 || discount.stripTrailingZeros().scale() > 2) throw ApiException.badRequest("INVALID_DISCOUNT", "Invalid discount");
        if (lines == null || lines.isEmpty()) throw ApiException.badRequest("EMPTY_CART", "Cart is empty");
        List<BigDecimal> list = new ArrayList<>();
        BigDecimal listSubtotal = BigDecimal.ZERO;
        for (Line l : lines) {
            if (l.qtyBase().signum() <= 0 || l.unitPrice().signum() < 0 || l.priceUnitQty().signum() <= 0)
                throw ApiException.badRequest("INVALID_LINE", "Invalid line");
            BigDecimal lineTotal = l.unitPrice().multiply(l.qtyBase()).divide(l.priceUnitQty(), 2, RoundingMode.HALF_UP);
            list.add(lineTotal);
            listSubtotal = listSubtotal.add(lineTotal);
        }
        if (listSubtotal.compareTo(delivery.minOrder()) < 0)
            throw ApiException.conflict("BELOW_MINIMUM_ORDER", "Minimum order value is " + delivery.minOrder().toPlainString());
        BigDecimal disc = discount.setScale(2);
        if (disc.signum() > 0 && disc.compareTo(listSubtotal) >= 0) throw ApiException.badRequest("INVALID_DISCOUNT", "Discount must be less than the order value");

        // spread the discount over the lines, proportionally, remainder to the largest line
        BigDecimal[] share = new BigDecimal[lines.size()];
        BigDecimal given = BigDecimal.ZERO;
        int largest = 0;
        for (int i = 0; i < share.length; i++) {
            share[i] = disc.signum() == 0 ? BigDecimal.ZERO.setScale(2) : disc.multiply(list.get(i)).divide(listSubtotal, 2, RoundingMode.HALF_UP);
            given = given.add(share[i]);
            if (list.get(i).compareTo(list.get(largest)) > 0) largest = i;
        }
        share[largest] = share[largest].add(disc.subtract(given));
        for (int i = 0; i < share.length; i++)
            if (share[i].signum() < 0 || share[i].compareTo(list.get(i)) > 0) throw ApiException.badRequest("INVALID_DISCOUNT", "Discount cannot be applied to this order");

        List<PricedLine> out = new ArrayList<>();
        BigDecimal subtotal = BigDecimal.ZERO, tax = BigDecimal.ZERO;
        for (int i = 0; i < lines.size(); i++) {
            Line l = lines.get(i);
            BigDecimal lineTotal = list.get(i).subtract(share[i]);
            BigDecimal lineTax = BigDecimal.ZERO.setScale(2);
            switch (l.taxClass()) {
                case "TAXABLE" -> lineTax = lineTotal.multiply(l.gstRate()).divide(HUNDRED.add(l.gstRate()), 2, RoundingMode.HALF_UP);
                case "EXEMPT" -> { }
                default -> throw ApiException.conflict("TAX_NOT_CONFIGURED", l.name() + " has no tax classification; it cannot be sold yet");
            }
            out.add(new PricedLine(l, lineTotal, lineTax, share[i]));
            subtotal = subtotal.add(lineTotal);
            tax = tax.add(lineTax);
        }
        BigDecimal fee = delivery.freeAbove() != null && listSubtotal.compareTo(delivery.freeAbove()) >= 0 ? BigDecimal.ZERO.setScale(2) : delivery.fee().setScale(2);
        BigDecimal total = subtotal.add(fee);
        if (total.signum() <= 0) throw ApiException.badRequest("INVALID_TOTAL", "Order total must be greater than zero");
        return new Priced(List.copyOf(out), subtotal.setScale(2), tax.setScale(2), fee, total.setScale(2), disc);
    }
}
