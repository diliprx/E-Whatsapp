package com.freshmart.whatsapp;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class InteractiveTest {
    @Test void staffSeeOnlyTheReadableBodyAndTheSpecRoundTrips() {
        String m = Interactive.buttons("Added 1 kg Tomato", List.of(new Interactive.Button("m:cart", "My cart")));
        assertThat(Interactive.is(m)).isTrue();
        assertThat(Interactive.bodyOf(m)).isEqualTo("Added 1 kg Tomato");
        assertThat(Interactive.specOf(m)).contains("\"type\":\"button\"").contains("m:cart");
        assertThat(Interactive.is("plain text")).isFalse();
        assertThat(Interactive.bodyOf("plain text")).isEqualTo("plain text");
    }

    @Test void whatsAppLimitsAreEnforcedSoALongNameNeverBreaksASend() {
        String longName = "Organic farm-fresh ripe red tomato from the hills";
        String m = Interactive.list("pick", "See items", "Vegetables", List.of(new Interactive.Row("p:1", longName, "x".repeat(200))));
        String spec = Interactive.specOf(m);
        assertThat(spec).doesNotContain(longName);
        assertThat(Interactive.clip(longName, 24).codePointCount(0, Interactive.clip(longName, 24).length())).isEqualTo(24);
        assertThat(Interactive.clip("short", 24)).isEqualTo("short");
        assertThat(Interactive.buttons("b", List.of(new Interactive.Button("a", "A very long button title indeed"))))
                .contains("A very long button \u2026".substring(0, 10));
    }

    @Test void clippingNeverSplitsAnEmoji() {
        String s = "\ud83c\udf45".repeat(30);                                      // 30 tomato emoji (surrogate pairs)
        String c = Interactive.clip(s, 24);
        assertThat(c.codePointCount(0, c.length())).isEqualTo(24);
        assertThat(Character.isLowSurrogate(c.charAt(0))).isFalse();
    }

    @Test void tooManyButtonsOrRowsAreRejectedRatherThanSentAndRefused() {
        assertThatThrownBy(() -> Interactive.buttons("b", List.of(new Interactive.Button("1", "a"), new Interactive.Button("2", "b"), new Interactive.Button("3", "c"), new Interactive.Button("4", "d"))))
                .isInstanceOf(IllegalArgumentException.class);
        List<Interactive.Row> rows = new ArrayList<>();
        for (int i = 0; i < 11; i++) rows.add(new Interactive.Row("r" + i, "t", null));
        assertThatThrownBy(() -> Interactive.list("b", "go", "s", rows)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> Interactive.buttons("b", List.of(new Interactive.Button("x".repeat(201), "a")))).isInstanceOf(IllegalArgumentException.class);
    }
}
