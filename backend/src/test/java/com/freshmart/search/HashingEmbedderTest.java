package com.freshmart.search;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class HashingEmbedderTest {
    private final HashingEmbedder e = new HashingEmbedder();

    private static double cos(float[] a, float[] b) { double s = 0; for (int i = 0; i < a.length; i++) s += a[i] * b[i]; return s; }

    @Test void vectorsAreDeterministicUnitLengthAndFixedSize() {
        float[] a = e.embed("Basmati Rice 1kg"), b = e.embed("basmati   rice 1KG!");
        assertThat(a).hasSize(Embedder.DIM);
        assertThat(cos(a, a)).isCloseTo(1.0, org.assertj.core.data.Offset.offset(1e-5));
        assertThat(cos(a, b)).isCloseTo(1.0, org.assertj.core.data.Offset.offset(1e-5));          // normalisation makes these identical
    }

    @Test void typosAndVariantsAreCloserThanUnrelatedWords() {
        float[] tomato = e.embed("tomato");
        assertThat(cos(tomato, e.embed("tomatoo"))).isGreaterThan(0.6);
        assertThat(cos(tomato, e.embed("tomatto"))).isGreaterThan(0.5);
        assertThat(cos(tomato, e.embed("sugar"))).isLessThan(0.3);
        assertThat(cos(e.embed("பருப்பு"), e.embed("பருப்பு வகை"))).isGreaterThan(0.5);          // works in Tamil script too
    }

    @Test void emptyOrSymbolOnlyTextHasNoVector() {
        assertThat(e.embed("")).isNull();
        assertThat(e.embed("  !!! ")).isNull();
        assertThat(e.embed(null)).isNull();
    }

    @Test void literalIsAValidPgvectorText() {
        assertThat(HashingEmbedder.literal(e.embed("rice"))).startsWith("[").endsWith("]").contains(",");
    }
}
