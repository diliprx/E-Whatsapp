package com.freshmart.catalogue;

import com.freshmart.common.ApiException;

import java.text.Normalizer;
import java.util.Locale;
import java.util.Set;

/** Canonical form for alias matching: NFKC, lower-case, zero-width/control characters removed, whitespace collapsed. */
public final class TextNormalizer {
    public static final Set<String> LANGS = Set.of("en", "ta", "ml", "te", "kn", "hi");
    private TextNormalizer() {}

    public static String alias(String raw) {
        if (raw == null) throw ApiException.badRequest("ALIAS_REQUIRED", "Alias is required");
        String s = Normalizer.normalize(raw, Normalizer.Form.NFKC)
                .replaceAll("[\\p{Cc}\\p{Cf}]", "")                 // control + zero-width (ZWJ/ZWNJ kept out of the match key)
                .toLowerCase(Locale.ROOT).replaceAll("\\s+", " ").trim();
        if (s.isEmpty() || s.length() > 80 || !s.codePoints().anyMatch(Character::isLetterOrDigit))
            throw ApiException.badRequest("ALIAS_INVALID", "Alias must be 1-80 characters and contain a letter or digit");
        return s;
    }

    public static String requireLang(String lang) {
        if (lang == null || !LANGS.contains(lang)) throw ApiException.badRequest("UNSUPPORTED_LANGUAGE", "Language must be one of en, ta, ml, te, kn, hi");
        return lang;
    }

    /** Escapes LIKE wildcards so user text is matched literally. */
    public static String likeLiteral(String s) { return s.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_"); }
}
