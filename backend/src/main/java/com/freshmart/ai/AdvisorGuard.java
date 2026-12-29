package com.freshmart.ai;

import org.springframework.stereotype.Component;

import java.util.Optional;
import java.util.regex.Pattern;

/** Everything an advisor says is untrusted input: it is re-validated here before anyone looks at it. */
@Component
public class AdvisorGuard {
    private static final Pattern SAFE_QUERY = Pattern.compile("[\\p{L}\\p{M}\\p{N} .'-]{2,60}");
    private final Advisor advisor;

    public AdvisorGuard(Advisor advisor) { this.advisor = advisor; }

    public boolean enabled() { return advisor.enabled(); }

    /** @return a vetted suggestion, or empty. Never throws: a misbehaving advisor simply yields no advice. */
    public Optional<Suggestion> advise(String customerText, String language) {
        if (!advisor.enabled()) return Optional.empty();
        try {
            var s = advisor.interpret(Redactor.redact(customerText), language == null ? "en" : language);
            if (s == null || s.isEmpty() || s.get().intent() == null) return Optional.empty();
            var sug = s.get();
            if (sug.intent() != Suggestion.Intent.SEARCH_PRODUCT) return Optional.of(new Suggestion(sug.intent(), null));
            String q = sug.productQuery() == null ? "" : sug.productQuery().trim();
            return SAFE_QUERY.matcher(q).matches() ? Optional.of(new Suggestion(Suggestion.Intent.SEARCH_PRODUCT, q)) : Optional.empty();   // anything odd (urls, commands, markup) is dropped
        } catch (RuntimeException e) {
            return Optional.empty();
        }
    }
}
