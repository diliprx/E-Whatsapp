package com.freshmart.search;

import java.text.Normalizer;
import java.util.Locale;

/** Canonical search text: NFKC, lower-case, only letters/marks/digits (marks keep Indic vowel signs intact), single spaces. */
public final class SearchText {
    private SearchText() {}

    public static String normalize(String raw) {
        if (raw == null) return "";
        return Normalizer.normalize(raw, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{M}\\p{N}]+", " ").trim();
    }
}
