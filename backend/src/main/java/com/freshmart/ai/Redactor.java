package com.freshmart.ai;

/** Strips personal data before any text could leave the system (DPDP data minimisation): phone/long numbers, e-mail addresses, 6-digit pincodes and URLs. Output is capped at 200 characters. */
public final class Redactor {
    private Redactor() {}

    public static String redact(String text) {
        if (text == null) return "";
        String t = text.replaceAll("[\\w.+-]+@[\\w-]+(\\.[\\w-]+)+", "[email]")
                .replaceAll("(?i)https?://\\S+|www\\.\\S+", "[link]")
                .replaceAll("\\+?\\d[\\d\\s-]{5,}\\d", "[number]")
                .replaceAll("(?<!\\d)\\d{6}(?!\\d)", "[pin]");
        return t.substring(0, Math.min(t.length(), 200));
    }
}
