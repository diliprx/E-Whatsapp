package com.freshmart.catalogue;

import com.freshmart.common.ApiException;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.*;

class QuantityTest {
    private static BigDecimal d(String s) { return new BigDecimal(s); }

    @Test void kilogramsConvertExactlyToGrams() {
        assertThat(Quantity.of(d("0.5"), Unit.KG).base()).isEqualByComparingTo("500");
        assertThat(Quantity.of(d("1.250"), Unit.KG).base()).isEqualByComparingTo("1250");
        assertThat(Quantity.of(d("0.001"), Unit.KG).base()).isEqualByComparingTo("1");
        assertThat(Quantity.of(d("2"), Unit.L).base()).isEqualByComparingTo("2000");
        assertThat(Quantity.of(d("250"), Unit.G).type()).isEqualTo(UnitType.WEIGHT);
    }

    @Test void noSilentRounding() {
        assertThatThrownBy(() -> Quantity.of(d("1.2345"), Unit.KG)).isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> Quantity.of(d("2.5"), Unit.PIECE)).isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> Quantity.of(d("0.5"), Unit.G)).isInstanceOf(ApiException.class);
    }

    @Test void rejectsZeroNegativeNullAndHuge() {
        assertThatThrownBy(() -> Quantity.of(BigDecimal.ZERO, Unit.KG)).isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> Quantity.of(d("-1"), Unit.KG)).isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> Quantity.of(null, Unit.KG)).isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> Quantity.of(d("10001"), Unit.KG)).isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> Quantity.of(d("1E+9"), Unit.G)).isInstanceOf(ApiException.class);
    }

    @Test void dimensionMismatchIsRefused() {
        assertThatThrownBy(() -> Quantity.of(d("1"), Unit.L).requireType(UnitType.WEIGHT)).isInstanceOf(ApiException.class);
        assertThat(Quantity.of(d("3"), Unit.PACK).requireType(UnitType.COUNT).base()).isEqualByComparingTo("3");
    }

    @Test void unknownUnitRejected() {
        assertThatThrownBy(() -> Unit.parse("stone")).isInstanceOf(ApiException.class);
        assertThat(Unit.parse(" KG ")).isEqualTo(Unit.KG);
    }

    @Test void aliasNormalisation() {
        assertThat(TextNormalizer.alias("  Thakkali \u200B  PAZHAM ")).isEqualTo("thakkali pazham");
        assertThat(TextNormalizer.alias("தக்காளி")).isEqualTo("தக்காளி");
        assertThatThrownBy(() -> TextNormalizer.alias("   ")).isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> TextNormalizer.alias("!!!")).isInstanceOf(ApiException.class);
        assertThat(TextNormalizer.likeLiteral("50%_off\\")).isEqualTo("50\\%\\_off\\\\");
    }
}
