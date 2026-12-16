package com.zingzing.pharmacy.observability;

import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Removes credentials and personal data from text before it is logged or kept in
 * telemetry: Authorization / x-goog-api-key headers, password, token and secret
 * fields, bearer tokens, JWTs, Google AI Studio keys and e-mail addresses.
 */
public final class SecretScrubber {

    public static final String MASK = "***";

    private static final List<Map.Entry<Pattern, String>> RULES = List.of(
            // key=value, key: value, "key":"value" for sensitive field names (headers, JSON, query strings)
            Map.entry(Pattern.compile("(?i)(\"?(?:authorization|x-goog-api-key|api[_-]?key|apikey|password|passwd|pwd|"
                    + "secret|client[_-]?secret|access[_-]?token|refresh[_-]?token|id[_-]?token|token|mcp[_-]?server[_-]?token|"
                    + "db[_-]?password|jwt[_-]?secret)\"?\\s*[:=]\\s*\"?)(?:bearer\\s+|basic\\s+)?[^\\s\"',;&}]+"),
                    "$1" + MASK),
            Map.entry(Pattern.compile("(?i)\\b(bearer|basic)\\s+[A-Za-z0-9._~+/=-]{6,}"), "$1 " + MASK),
            Map.entry(Pattern.compile("eyJ[A-Za-z0-9_-]{5,}\\.[A-Za-z0-9_-]{5,}\\.[A-Za-z0-9_-]{5,}"), MASK),
            Map.entry(Pattern.compile("AIza[0-9A-Za-z_\\-]{20,}"), "AIza" + MASK),
            Map.entry(Pattern.compile("AQ\\.[0-9A-Za-z_\\-]{16,}"), "AQ." + MASK),
            Map.entry(Pattern.compile("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}"), MASK + "@" + MASK));

    private SecretScrubber() {
    }

    public static String scrub(String text) {
        if (text == null || text.isEmpty()) {
            return text;
        }
        String s = text;
        for (Map.Entry<Pattern, String> rule : RULES) {
            Matcher m = rule.getKey().matcher(s);
            if (m.find()) {
                s = m.replaceAll(rule.getValue());
            }
        }
        return s;
    }

    /** Scrubbed, single-line and at most maxLength characters: safe for a telemetry reason field. */
    public static String sanitizeReason(String text, int maxLength) {
        if (text == null || text.isBlank()) {
            return null;
        }
        String s = scrub(text).replaceAll("[\\r\\n\\t]+", " ").trim();
        return s.length() > maxLength ? s.substring(0, maxLength) + "…" : s;
    }
}
