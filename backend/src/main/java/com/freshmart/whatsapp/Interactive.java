package com.freshmart.whatsapp;

import tools.jackson.databind.json.JsonMapper;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * WhatsApp interactive messages (reply buttons, list pickers, "share location" request). A queued reply is plain text; an interactive one carries its
 * Cloud API structure after a separator, so it travels through the same encrypted outbox. {@link #bodyOf} gives the readable text that staff see and that
 * is sent as a fallback if Meta refuses the interactive form. Everything here enforces WhatsApp's own limits so a long product name can never make a send fail.
 *
 * Tap ids are untrusted input when they come back: the engine validates every id against what it offered and never believes an amount in an id.
 */
final class Interactive {
    private static final String SEP = "\u001FIX\u001F";
    private static final JsonMapper JSON = JsonMapper.builder().build();

    record Button(String id, String title) {}
    record Row(String id, String title, String description) {}

    private Interactive() {}

    static boolean is(String text) { return text != null && text.contains(SEP); }
    static String bodyOf(String text) { return text == null ? null : is(text) ? text.substring(0, text.indexOf(SEP)) : text; }
    static String specOf(String text) { return text.substring(text.indexOf(SEP) + SEP.length()); }

    /** Up to 3 tappable reply buttons. */
    static String buttons(String body, List<Button> buttons) {
        if (buttons.isEmpty() || buttons.size() > 3) throw new IllegalArgumentException("WhatsApp allows 1-3 reply buttons");
        List<Map<String, Object>> bs = new ArrayList<>();
        for (Button b : buttons) bs.add(Map.of("type", "reply", "reply", Map.of("id", id(b.id()), "title", clip(b.title(), 20))));
        Map<String, Object> spec = new LinkedHashMap<>();
        spec.put("type", "button");
        spec.put("body", Map.of("text", clip(body, 1024)));
        spec.put("action", Map.of("buttons", bs));
        return encode(body, spec);
    }

    /** A picker with up to 10 rows (WhatsApp's limit across the whole list). */
    static String list(String body, String buttonLabel, String sectionTitle, List<Row> rows) {
        if (rows.isEmpty() || rows.size() > 10) throw new IllegalArgumentException("WhatsApp allows 1-10 list rows");
        List<Map<String, Object>> rs = new ArrayList<>();
        for (Row r : rows) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", id(r.id())); row.put("title", clip(r.title(), 24));
            if (r.description() != null && !r.description().isBlank()) row.put("description", clip(r.description(), 72));
            rs.add(row);
        }
        Map<String, Object> spec = new LinkedHashMap<>();
        spec.put("type", "list");
        spec.put("body", Map.of("text", clip(body, 1024)));
        spec.put("action", Map.of("button", clip(buttonLabel, 20), "sections", List.of(Map.of("title", clip(sectionTitle, 24), "rows", rs))));
        return encode(body, spec);
    }

    /** A "Send location" button; the customer's reply arrives as a location message. */
    static String locationRequest(String body) {
        Map<String, Object> spec = new LinkedHashMap<>();
        spec.put("type", "location_request_message");
        spec.put("body", Map.of("text", clip(body, 1024)));
        spec.put("action", Map.of("name", "send_location"));
        return encode(body, spec);
    }

    private static String encode(String body, Map<String, Object> spec) { return clip(body, 1024) + SEP + JSON.writeValueAsString(spec); }

    private static String id(String s) {
        if (s == null || s.isEmpty() || s.length() > 200) throw new IllegalArgumentException("invalid interactive id");
        return s;
    }

    /** Clips on code points so an emoji or Tamil conjunct is never cut in half. */
    static String clip(String s, int max) {
        if (s == null) return "";
        String t = s.strip();
        if (t.codePointCount(0, t.length()) <= max) return t;
        int end = t.offsetByCodePoints(0, max - 1);
        return t.substring(0, end) + "\u2026";
    }
}
