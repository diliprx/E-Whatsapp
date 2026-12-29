package com.freshmart.ai;

import org.springframework.stereotype.Component;

import java.util.Optional;

/** Default: no language model is connected, so nothing is ever sent anywhere. A real advisor needs your explicit approval, an API key and a DPDP review. */
@Component
public class NoAdvisor implements Advisor {
    @Override public boolean enabled() { return false; }
    @Override public Optional<Suggestion> interpret(String redactedText, String language) { return Optional.empty(); }
}
