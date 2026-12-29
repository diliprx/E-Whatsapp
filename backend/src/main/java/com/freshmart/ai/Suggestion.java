package com.freshmart.ai;

/** The ONLY shape of advice the system accepts from an advisor: an intent from a fixed list and a short product search phrase. */
public record Suggestion(Intent intent, String productQuery) {
    public enum Intent { SEARCH_PRODUCT, GREETING, ORDER_STATUS, TALK_TO_PERSON, UNKNOWN }
}
