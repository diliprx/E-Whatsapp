package com.freshmart.catalogue;

import com.freshmart.common.ApiException;

import java.math.BigDecimal;

/**
 * A positive quantity normalised to BASE units (g / ml / piece) with exact decimal arithmetic.
 * Precision rules: kg and l accept up to 3 decimals (= 1 g / 1 ml); g, ml and count units must be whole numbers.
 * Example: 0.5 kg -> 500 g. 1.2345 kg and 2.5 pieces are rejected rather than silently rounded.
 */
public record Quantity(BigDecimal base, UnitType type) {
    private static final BigDecimal MAX_BASE = new BigDecimal("10000000");   // 10,000 kg / 10,000 l / 10,000,000 pieces

    public static Quantity of(BigDecimal value, Unit unit) {
        if (value == null || unit == null) throw ApiException.badRequest("QUANTITY_REQUIRED", "Quantity and unit are required");
        BigDecimal v = value.stripTrailingZeros();
        if (v.signum() <= 0) throw ApiException.badRequest("QUANTITY_NOT_POSITIVE", "Quantity must be greater than zero");
        if (Math.max(v.scale(), 0) > unit.maxScale())
            throw ApiException.badRequest("QUANTITY_PRECISION", "Too many decimal places for " + unit.code());
        BigDecimal base = v.multiply(unit.factor()).setScale(3);
        if (base.compareTo(MAX_BASE) > 0) throw ApiException.badRequest("QUANTITY_TOO_LARGE", "Quantity too large");
        return new Quantity(base, unit.type());
    }

    /** Rebuilds a quantity from an already-validated base amount (e.g. read back from a cart). */
    public static Quantity ofBase(BigDecimal base, UnitType type) {
        if (base == null || type == null || base.signum() <= 0 || base.compareTo(MAX_BASE) > 0) throw ApiException.badRequest("QUANTITY_INVALID", "Invalid quantity");
        return new Quantity(base.setScale(3, java.math.RoundingMode.UNNECESSARY), type);
    }

    /** Fails if this quantity's dimension differs from the product's (e.g. litres of a weight-based product). */
    public Quantity requireType(UnitType expected) {
        if (type != expected) throw ApiException.badRequest("UNIT_MISMATCH", "Unit does not match the product's unit type");
        return this;
    }
}
