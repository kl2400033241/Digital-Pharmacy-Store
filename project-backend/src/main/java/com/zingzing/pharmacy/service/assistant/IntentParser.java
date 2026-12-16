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
            "\\b(audit|inventory|analytics?|sales|revenue|low[- ]?stock|forecast|restock|re-?stock|reconcil\\w*|"
                    + "consisten\\w*|top[- ]sell\\w*|turnaround|valuation)\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern LLM_INSIGHTS = Pattern.compile(
            "\\b(llm|telemetry|observability|alerts?|model (metrics|performance|stats|comparison)|"
                    + "(gemini|ai) (metrics|performance|stats|mistakes))\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern REORDER = Pattern.compile(
            "\\b(re-?order|order (it |that |them )?again|repeat (my )?(last |previous )?(order|prescription)|same (order )?again|"
                    + "buy (it |that |them )?again)\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern TRACK = Pattern.compile(
            "\\b(track\\w*|where('?s| is)|status|deliver(y|ed)|shipped|my orders?|order history|latest order|"
                    + "last order|recent orders?|past orders?|arriv\\w*)\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern ORDER = Pattern.compile(
            "\\b(?:order|buy|purchase|get me|i need|i want|send me|deliver me)\\b\\s*(.*)$", Pattern.CASE_INSENSITIVE);
    /** Item key set when a trailing bare number might be the strength rather than a count ("cetirizine 10"). */
    public static final String NUMBER_MAY_BE_STRENGTH = "number_may_be_strength";

    /** Dosage and concentration units: a number next to one of these is a strength, never a count. */
    private static final Pattern DOSAGE_UNIT = Pattern.compile(
            "^(mg|mgs|mcg|µg|ug|g|gm|gms|gram|grams|kg|ml|mls|l|ltr|litre|liter|iu|%|w/w|w/v|v/v)$", Pattern.CASE_INSENSITIVE);
    /** A number glued to a dosage unit ("650mg", "1%", "60000iu"). */
    private static final Pattern GLUED_DOSAGE = Pattern.compile(
            "^\\d+(?:\\.\\d+)?(mg|mcg|µg|ug|g|gm|ml|l|iu|%)$", Pattern.CASE_INSENSITIVE);
    /** Pack words: after a leading count they describe what is counted ("2 strips of …"). */
    private static final Pattern PACK_UNIT = Pattern.compile(
            "^(strips?|packs?|packets?|boxes?|bottles?|units?|tubes?|sachets?|pieces?|pcs|tablets?|tabs?|capsules?|caps?|"
                    + "vials?|cans?|jars?|rolls?)$", Pattern.CASE_INSENSITIVE);
    private static final Pattern MULTIPLIER = Pattern.compile("^(x|\\*|qty|quantity|qnty|times)$", Pattern.CASE_INSENSITIVE);
    private static final Pattern COUNT = Pattern.compile("^\\d{1,3}$");
    private static final int MAX_IMPLICIT_COUNT = 50;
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
            Map.entry("nine", 9), Map.entry("ten", 10), Map.entry("eleven", 11), Map.entry("twelve", 12),
            Map.entry("dozen", 12), Map.entry("couple", 2), Map.entry("pair", 2));

    private IntentParser() {
    }

    public static Intent parse(String message, boolean admin) {
        String text = message == null ? "" : message.trim();
        String lower = text.toLowerCase(Locale.ROOT);
        Matcher tracking = TRACKING.matcher(text);
        String trackingNumber = tracking.find() ? tracking.group(1).toUpperCase(Locale.ROOT) : null;

        if (admin && LLM_INSIGHTS.matcher(lower).find()) {
            return new Intent("llm_insights", Map.of());
        }
        if (admin && ANALYTICS.matcher(lower).find()) {
            return new Intent(analyticsTool(lower), Map.of());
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

    public static List<Map<String, Object>> parseItems(String fragment) {
        List<Map<String, Object>> items = new ArrayList<>();
        String cleaned = FILLER.matcher(fragment == null ? "" : fragment).replaceAll(" ")
                .replaceAll("[?!]|\\.(?!\\d)", " ")            // keep decimals such as 0.65%
                .replaceAll("\\b(to|in) (my )?cart\\b", " ").trim();
        for (String segment : SPLIT.split(cleaned)) {
            Map<String, Object> item = parseItem(segment);
            if (item != null) {
                items.add(item);
            }
        }
        return items;
    }

    /**
     * Splits one order line into a medicine phrase and a count. Works on tokens, so it
     * applies to any catalog item:
     * <ul>
     *   <li>leading count: "2 oral rehydration salts", "two pulse oximeters", "3x cetirizine",
     *       "2 strips of paracetamol" (the pack word is dropped)</li>
     *   <li>explicit multiplier: "saline nasal spray * 2", "cetirizine x 3", "cetirizine x3", "ibuprofen qty 2"</li>
     *   <li>trailing bare count: "cetirizine 2", "paracetamol 650 mg 2"</li>
     * </ul>
     * Numbers tied to dosage units (650 mg, 1% w/w, 60000 IU) or pack sizes ("pack of 20",
     * "50 strips", "1 unit") stay part of the phrase. A trailing bare number that could also be
     * the strength ("cetirizine 10") is returned as a count with {@link #NUMBER_MAY_BE_STRENGTH},
     * so the caller can check it against the matched medicine's strength.
     */
    public static Map<String, Object> parseItem(String segment) {
        String s = segment == null ? "" : segment.trim()
                .replace('×', 'x')
                .replaceAll("\\*", " * ")
                .replaceAll("(?i)(^|\\s)x(\\d{1,3})\\s*$", "$1x $2")   // "cetirizine x3"
                .replaceAll("(?i)^(\\d{1,3})x\\s", "$1 x ");          // "3x cetirizine"
        List<String> tokens = new ArrayList<>(Arrays.asList(s.trim().split("\\s+")));
        tokens.removeIf(String::isBlank);
        if (tokens.isEmpty()) {
            return null;
        }

        Integer trailing = null;
        boolean trailingAmbiguous = false;
        int n = tokens.size();
        if (n >= 3 && COUNT.matcher(tokens.get(n - 1)).matches() && MULTIPLIER.matcher(tokens.get(n - 2)).matches()) {
            trailing = Integer.parseInt(tokens.get(n - 1));           // "… x 3", "… * 2", "… qty 2"
            tokens.subList(n - 2, n).clear();
        } else if (n >= 2 && COUNT.matcher(tokens.get(n - 1)).matches()) {
            String prev = tokens.get(n - 2);
            int value = Integer.parseInt(tokens.get(n - 1));
            boolean afterDosage = DOSAGE_UNIT.matcher(prev).matches() || GLUED_DOSAGE.matcher(prev).matches();
            boolean packSize = prev.equalsIgnoreCase("of") || COUNT.matcher(prev).matches();
            if (afterDosage) {
                trailing = value;                                     // "paracetamol 650 mg 2"
                tokens.remove(n - 1);
            } else if (!packSize && value >= 1 && value <= MAX_IMPLICIT_COUNT) {
                trailing = value;                                     // "cetirizine 2" (or a strength: "cetirizine 10")
                trailingAmbiguous = true;
                tokens.remove(n - 1);
            }
        }

        Integer leading = null;
        String first = tokens.get(0).toLowerCase(Locale.ROOT);
        String next = tokens.size() > 1 ? tokens.get(1) : null;
        boolean firstIsCount = COUNT.matcher(first).matches() || WORDS.containsKey(first);
        boolean nextIsDosage = next != null && DOSAGE_UNIT.matcher(next).matches();
        if (firstIsCount && next != null && !nextIsDosage) {
            leading = COUNT.matcher(first).matches() ? Integer.parseInt(first) : WORDS.get(first);
            tokens.remove(0);
            String word = tokens.isEmpty() ? "" : tokens.get(0).toLowerCase(Locale.ROOT);
            if ((first.equals("a") || first.equals("an")) && tokens.size() > 1
                    && (word.equals("couple") || word.equals("pair") || word.equals("dozen"))) {
                leading = WORDS.get(word);                                          // "a couple of …", "a dozen …"
                tokens.remove(0);
            }
            if (!tokens.isEmpty() && tokens.get(0).equalsIgnoreCase("of")) {      // "a couple of …"
                tokens.remove(0);
            }
            if (!tokens.isEmpty() && MULTIPLIER.matcher(tokens.get(0)).matches()) {
                tokens.remove(0);
            }
            if (tokens.size() > 1 && PACK_UNIT.matcher(tokens.get(0)).matches()) {
                tokens.remove(0);
                if (!tokens.isEmpty() && tokens.get(0).equalsIgnoreCase("of")) {
                    tokens.remove(0);
                }
            }
        }

        int quantity;
        boolean mayBeStrength = false;
        if (leading != null && trailing != null && trailingAmbiguous) {
            tokens.add(String.valueOf(trailing));                      // "2 cetirizine 10": 10 is the strength
            quantity = leading;
        } else if (trailing != null) {
            quantity = trailing;
            mayBeStrength = trailingAmbiguous;
        } else {
            quantity = leading == null ? 1 : leading;
        }

        String name = String.join(" ", tokens).replaceAll("(?i)^(of|the)\\s+", "").trim();
        if (name.isBlank() || name.matches("[\\d\\s.%*x]+") || GENERIC_ITEMS.contains(name.toLowerCase(Locale.ROOT))) {
            return null;
        }
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("name", name);
        item.put("quantity", quantity);
        if (mayBeStrength) {
            item.put(NUMBER_MAY_BE_STRENGTH, true);
        }
        return item;
    }

    /** Native admin analytics tool for a request: reconciliation, sales or (by default) the inventory audit. */
    static String analyticsTool(String lower) {
        if (lower.matches(".*\\b(reconcil\\w*|consisten\\w*|integrity|mismatch)\\b.*")) {
            return "stock_reconciliation";
        }
        if (lower.matches(".*\\b(sales|revenue|analytics?|top[- ]sell\\w*|turnaround|payment)\\b.*")
                && !lower.matches(".*\\b(inventory|stock|restock|forecast|valuation|audit)\\b.*")) {
            return "sales_analytics";
        }
        return "inventory_audit";
    }
}
