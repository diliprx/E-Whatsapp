package com.freshmart.ai;

import java.util.Optional;

/**
 * Port for an optional language-model helper. It may only INTERPRET what a customer typed; it can never act.
 * The result type deliberately has no field for prices, stock, payments, discounts or order changes, so nothing like that can be expressed,
 * let alone executed. Whatever it suggests is re-run through the normal server-side search and the customer must still confirm.
 */
public interface Advisor {
    boolean enabled();

    /** @param redactedText customer text with personal data already removed. */
    Optional<Suggestion> interpret(String redactedText, String language);
}
