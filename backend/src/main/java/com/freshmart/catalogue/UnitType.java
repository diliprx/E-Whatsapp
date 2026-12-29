package com.freshmart.catalogue;

import java.math.BigDecimal;

/** Dimension of a product. Stock is always kept in the canonical base unit of its dimension. */
public enum UnitType {
    WEIGHT("g", new BigDecimal("1000")),
    VOLUME("ml", new BigDecimal("1000")),
    COUNT("piece", BigDecimal.ONE);

    private final String baseUnit;
    private final BigDecimal defaultPriceUnitQty;

    UnitType(String baseUnit, BigDecimal defaultPriceUnitQty) {
        this.baseUnit = baseUnit;
        this.defaultPriceUnitQty = defaultPriceUnitQty;
    }

    public String baseUnit() { return baseUnit; }
    /** Prices are quoted per kg / per litre / per piece by default. */
    public BigDecimal defaultPriceUnitQty() { return defaultPriceUnitQty; }
}
