package com.freshmart.catalogue;

import com.freshmart.common.ApiException;

import java.math.BigDecimal;
import java.util.Locale;

/** Customer-facing units and their exact conversion to base units (1 kg = 1000 g). */
public enum Unit {
    KG("kg", UnitType.WEIGHT, 1000, 3), G("g", UnitType.WEIGHT, 1, 0),
    L("l", UnitType.VOLUME, 1000, 3), ML("ml", UnitType.VOLUME, 1, 0),
    PIECE("piece", UnitType.COUNT, 1, 0), PACK("pack", UnitType.COUNT, 1, 0), BUNDLE("bundle", UnitType.COUNT, 1, 0);

    private final String code;
    private final UnitType type;
    private final BigDecimal factor;
    private final int maxScale;

    Unit(String code, UnitType type, int factor, int maxScale) {
        this.code = code; this.type = type; this.factor = BigDecimal.valueOf(factor); this.maxScale = maxScale;
    }

    public String code() { return code; }
    public UnitType type() { return type; }
    BigDecimal factor() { return factor; }
    int maxScale() { return maxScale; }

    public static Unit parse(String s) {
        if (s != null) for (Unit u : values()) if (u.code.equals(s.trim().toLowerCase(Locale.ROOT))) return u;
        throw ApiException.badRequest("UNSUPPORTED_UNIT", "Unsupported unit");
    }
}
