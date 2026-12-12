package com.zingzing.pharmacy.service.assistant;

import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Built-in, deterministic understanding of pharmacy requests. It is the last
 * step of the engine fallback chain, so searching, ordering, tracking,
 * reordering and admin analytics keep working with no AI model at all.
 * It produces the same tool calls the AI model would.
 */
public final class IntentParser {

    public record Intent(String tool, Map<String, Object> args) {
    }

    private static final Pattern TRACKING = Pattern.compile("\\b(ZZP[0-9A-Z]{6,20})\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern ANALYTICS = Pattern.compile(
            "\\b(mpi|audit|inventory|analytics?|sales|revenue|low[- ]?stock|forecast|restock|re-?stock|reconcil\\w*|"
                    + "consisten\\w*|batch|top[- ]sell\\w*|turnaround|valuation)\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern REORDER = Pattern.compile(
            "\\b(re-?order|order (it |that |them )?again|repeat (my )?(last |previous )?(order|prescription)|same (order )?again|"
                    + "buy (it |that |them )?again)\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern TRACK = Pattern.compile(
            "\\b(track\\w*|where('?s| is)|status|deliver(y|ed)|shipped|my orders?|order history|latest order|"
                    + "last order|recent orders?|past orders?|arriv\\w*)\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern ORDER = Pattern.compile(
            "\\b(?:order|buy|purchase|get me|i need|i want|send me|deliver me)\\b\\s*(.*)$", Pattern.CASE_INSENSITIVE);
    private static final Pattern ITEM = Pattern.compile(
            "^\\s*(?:(\\d{1,3})|(one|two|three|four|five|six|seven|eight|nine|ten|an|a)\\b)?\\s*(?:x\\s+)?"
                    + "(?:(?:strips?|packs?|packets?|boxes?|bottles?|units?|tubes?|sachets?|pieces?|pcs|tablets?|capsules?)\\s+(?:of\\s+)?)?"
                    + "(.+?)\\s*(?:(?:x|\\*)\\s*(\\d{1,3}))?\\s*$", Pattern.CASE_INSENSITIVE);
    private static final Pattern SPLIT = Pattern.compile("\\s*(?:,|;|&|\\+|\\band\\b|\\bplus\\b)\\s*", Pattern.CASE_INSENSITIVE);
    private static final Pattern FILLER = Pattern.compile(
            "\\b(please|pls|kindly|for me|now|today|asap|thanks?|thank you|can you|could you|would you|some)\\b",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern SEARCH_WORDS = Pattern.compile(
            "\\b(check|search|find|show|look ?up|list|is|are|do|does|you|we|have|has|any|in stock|stock|available|"
                    + "availability|price|prices|cost|costs|how much|much|of|for|the|a|an|me|my|what|which|medicines?|"
                    + "medications?|drugs?|there|about|info|information|details?|tell|need|want|left|it|its|there)\\b",
            Pattern.CASE_INSENSITIVE);
    private static final Set<String> GENERIC_ITEMS = Set.of("medicine", "medicines", "something", "stuff", "items",
            "medication", "medications", "drugs", "my medicines", "it", "them", "that");
    private static final Map<String, Integer> WORDS = Map.ofEntries(Map.entry("a", 1), Map.entry("an", 1),
            Map.entry("one", 1), Map.entry("two", 2), Map.entry("three", 3), Map.entry("four", 4),
            Map.entry("five", 5), Map.entry("six", 6), Map.entry("seven", 7), Map.entry("eight", 8),
            Map.entry("nine", 9), Map.entry("ten", 10));

    private IntentParser() {
    }

    public static Intent parse(String message, boolean admin) {
        String text = message == null ? "" : message.trim();
        String lower = text.toLowerCase(Locale.ROOT);
        Matcher tracking = TRACKING.matcher(text);
        String trackingNumber = tracking.find() ? tracking.group(1).toUpperCase(Locale.ROOT) : null;

        if (admin && ANALYTICS.matcher(lower).find()) {
            return new Intent("run_batch_analytics", Map.of("job", analyticsJob(lower)));
        }
        if (!admin && REORDER.matcher(lower).find()) {
            return new Intent("reorder_last_order", trackingNumber == null ? Map.of() : Map.of("tracking_number", trackingNumber));
        }
        if (trackingNumber != null) {
            return new Intent("track_orders", Map.of("tracking_number", trackingNumber));
        }
        if (TRACK.matcher(lower).find() && !lower.matches(".*\\b(in stock|available|price)\\b.*")) {
            boolean list = lower.matches(".*\\b(orders|history|recent|past|all)\\b.*");
            return new Intent("track_orders", list ? Map.of() : Map.of("latest", true));
        }
        Matcher order = ORDER.matcher(text);
        if (!admin && order.find()) {
            List<Map<String, Object>> items = parseItems(order.group(1));
            return new Intent("preview_order", Map.of("items", items));
        }
        String query = SEARCH_WORDS.matcher(FILLER.matcher(text).replaceAll(" ")).replaceAll(" ")
                .replaceAll("[?!.]", " ").replaceAll("\\s+", " ").trim();
        return new Intent("search_medicines", Map.of("query", query));
    }

    static List<Map<String, Object>> parseItems(String fragment) {
        List<Map<String, Object>> items = new ArrayList<>();
        String cleaned = FILLER.matcher(fragment == null ? "" : fragment).replaceAll(" ")
                .replaceAll("[?!.]", " ").replaceAll("\\b(to|in) (my )?cart\\b", " ").trim();
        for (String segment : SPLIT.split(cleaned)) {
            Matcher m = ITEM.matcher(segment);
            if (!m.matches()) {
                continue;
            }
            String name = m.group(3).replaceAll("^(of|the)\\s+", "").trim();
            if (name.isBlank() || GENERIC_ITEMS.contains(name.toLowerCase(Locale.ROOT))) {
                continue;
            }
            int qty = 1;
            if (m.group(1) != null) {
                qty = Integer.parseInt(m.group(1));
            } else if (m.group(2) != null) {
                qty = WORDS.get(m.group(2).toLowerCase(Locale.ROOT));
            } else if (m.group(4) != null) {
                qty = Integer.parseInt(m.group(4));
            }
            items.add(Map.of("name", name, "quantity", qty));
        }
        return items;
    }

    private static String analyticsJob(String lower) {
        if (lower.matches(".*\\b(reconcil\\w*|consisten\\w*|integrity|mismatch)\\b.*")) {
            return "reconcile";
        }
        if (lower.matches(".*\\b(sales|revenue|analytics?|top[- ]sell\\w*|turnaround|payment)\\b.*")
                && !lower.matches(".*\\b(inventory|stock|restock|forecast)\\b.*")) {
            return "analytics";
        }
        if (lower.matches(".*\\b(inventory|audit|low[- ]?stock|forecast|restock|re-?stock|valuation)\\b.*")
                && !lower.matches(".*\\b(full|everything|all)\\b.*")) {
            return "inventory";
        }
        return "all";
    }
}
