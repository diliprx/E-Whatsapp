package com.freshmart.search;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class EditDistanceTest {
    @Test void countsInsertDeleteSubstituteAndSwap() {
        assertThat(EditDistance.osa("tomato", "tomato")).isZero();
        assertThat(EditDistance.osa("tomto", "tomato")).isEqualTo(1);
        assertThat(EditDistance.osa("onoin", "onion")).isEqualTo(1);        // adjacent swap
        assertThat(EditDistance.osa("suger", "sugar")).isEqualTo(1);
        assertThat(EditDistance.osa("kitten", "sitting")).isEqualTo(3);
    }

    @Test void shortWordsMustMatchExactlyAndEveryQueryWordMustMatch() {
        assertThat(EditDistance.fuzzy("tea", "tee powder")).isZero();                 // 3 letters: no tolerance (avoids tea/tee, oil/oal)
        assertThat(EditDistance.fuzzy("tea powdr", "tea powder")).isGreaterThan(0.8);
        assertThat(EditDistance.fuzzy("rice laptop", "basmati rice")).isZero();       // one word has no match: no result
        assertThat(EditDistance.fuzzy("தக்காலி", "தக்காளி")).isGreaterThan(0.6);        // works in Tamil script
        assertThat(EditDistance.fuzzy("sugar", "salt")).isZero();
    }
}
