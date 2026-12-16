package com.zingzing.pharmacy.service.prescription;

import com.zingzing.pharmacy.service.assistant.IntentParser;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Turns one line of prescription text (from OCR) into a medicine phrase, strength,
 * pack count, dosage schedule and duration. Header lines (doctor, patient, date,
 * clinic) are skipped. Example: "1. Tab. Paracetamol 650mg 1-0-1 x 5 days Qty: 2"
 * gives name "Paracetamol", strength "650 mg", quantity 2, dosage "1-0-1", duration "5 days".
 */
public final class PrescriptionLineParser {

    /**
     * quantityGiven: the line states a pack count ("Qty 2", "#3", "2 strips", "x2"). Otherwise the quantity
     * is 1 and the scan derives packs from the schedule and duration (see {@link #totalDoses}).
     */
    public record ParsedLine(String line, String name, String strength, int quantity, String dosage, String duration,
                             boolean quantityGiven) {
        /** Phrase for the catalog matcher: the name plus its strength. */
        public String query() {
            return strength == null ? name : name + " " + strength;
        }
    }

    private static final int MAX_QTY = 50;
    private static final Pattern HEADER = Pattern.compile(
            "(?i)^(dr\\.?\\s|doctor|patient|name\\s*:|age\\b|sex\\b|gender|date\\b|d\\.o\\.b|address|phone|mobile|tel\\b|"
                    + "reg(istration)?\\.?\\s*(no|number)|clinic|hospital|signature|sign\\b|diagnosis|dx\\b|c/o\\b|"
                    + "complaints?|advice|follow[- ]?up|review after|mbbs|md\\b|email|www\\.|http)");
    private static final Pattern NUMBERING = Pattern.compile("^\\s*(?:\\(?\\d{1,2}[.)]|[-*•·>]+)\\s*");
    private static final Pattern RX_MARK = Pattern.compile("(?i)^(?:rx|℞)\\b[\\s.:-]*");
    private static final Pattern FORM_PREFIX = Pattern.compile(
            "(?i)^(?:(?:tab|tabs|tablet|cap|caps|capsule|syp|syr|inj|oint|susp|sol|drops?)\\b\\.?\\s+|[tc]\\.\\s*)(?=[a-z])");
    /** "Amox 500", "Cet 10": a bare number after the name is the strength in mg (counts are written x2, #2, Qty 2). */
    private static final Pattern BARE_STRENGTH = Pattern.compile("^(.*[A-Za-z].*?)\\s+(\\d{1,4}(?:\\.\\d+)?)$");
    private static final double MIN_BARE_STRENGTH = 5;
    private static final Pattern QTY_EXPLICIT = Pattern.compile(
            "(?i)(?:\\bqty|\\bquantity|\\bqnty|#|\\bno\\.)\\s*[:=.]?\\s*(\\d{1,3})\\b");
    private static final Pattern QTY_PACKS = Pattern.compile(
            "(?i)\\b(?:x\\s*)?(\\d{1,3})\\s*(?:strips?|packs?|packets?|bottles?|boxes|box|tubes?|sachets?|vials?)\\b");
    private static final Pattern DURATION = Pattern.compile(
            "(?i)\\b(?:x|for|×)?\\s*(\\d{1,3})\\s*(days?|d\\b|weeks?|wks?|months?|mths?)\\b");
    private static final Pattern SCHEDULE = Pattern.compile("\\b\\d\\s*-\\s*\\d\\s*-\\s*\\d(?:\\s*-\\s*\\d)?\\b");
    private static final Pattern FREQUENCY = Pattern.compile(
            "(?i)\\b(once daily|twice daily|thrice daily|once a day|twice a day|three times a day|once weekly|once a week|"
                    + "od|bd|bid|tds|tid|qid|qds|hs|sos|prn|stat|daily|weekly|at night|after food|before food|"
                    + "after meals?|before meals?|morning|night|bedtime|empty stomach)\\b");
    private static final Pattern STRENGTH = Pattern.compile(
            "(?i)\\b(\\d+(?:\\.\\d+)?)\\s*(mg|mcg|µg|g|gm|ml|iu|%)(?![a-z])");

    private static final Pattern DURATION_TEXT = Pattern.compile("(?i)(\\d{1,3})\\s*(days?|d\\b|weeks?|wks?|w\\b|months?|mths?|m\\b)");
    private static final Map<String, Double> PER_DAY = Map.ofEntries(
            Map.entry("od", 1.0), Map.entry("hs", 1.0), Map.entry("daily", 1.0), Map.entry("once daily", 1.0),
            Map.entry("once a day", 1.0), Map.entry("at night", 1.0), Map.entry("bedtime", 1.0),
            Map.entry("bd", 2.0), Map.entry("bid", 2.0), Map.entry("twice daily", 2.0), Map.entry("twice a day", 2.0),
            Map.entry("tds", 3.0), Map.entry("tid", 3.0), Map.entry("thrice daily", 3.0), Map.entry("three times a day", 3.0),
            Map.entry("qid", 4.0), Map.entry("qds", 4.0),
            Map.entry("weekly", 1.0 / 7), Map.entry("once weekly", 1.0 / 7), Map.entry("once a week", 1.0 / 7));

    private PrescriptionLineParser() {
    }

    /**
     * Total doses for a course, e.g. "1-1-1" for "5 days" = 15, "BD" for "1 week" = 14. Null when the
     * schedule or the duration is missing, or the medicine is only taken as needed (SOS / PRN).
     */
    public static Integer totalDoses(String dosage, String duration) {
        if (dosage == null || duration == null) {
            return null;
        }
        String d = dosage.toLowerCase(Locale.ROOT);
        if (d.matches(".*\\b(sos|prn|stat)\\b.*")) {
            return null;
        }
        Double perDay = null;
        Matcher sched = SCHEDULE.matcher(d);
        if (sched.find()) {
            perDay = (double) sched.group().chars().filter(Character::isDigit).map(ch -> ch - '0').sum();
        } else {
            Matcher f = FREQUENCY.matcher(d);
            while (perDay == null && f.find()) {
                perDay = PER_DAY.get(f.group(1).toLowerCase(Locale.ROOT));
            }
        }
        Matcher t = DURATION_TEXT.matcher(duration);
        if (perDay == null || perDay <= 0 || !t.find()) {
            return null;
        }
        String unit = t.group(2).toLowerCase(Locale.ROOT);
        int days = Integer.parseInt(t.group(1)) * (unit.startsWith("w") ? 7 : unit.startsWith("m") ? 30 : 1);
        long doses = Math.round(Math.ceil(perDay * days));
        return doses <= 0 ? null : (int) Math.min(doses, 1000);
    }

    public static List<ParsedLine> parseAll(List<String> lines) {
        List<ParsedLine> out = new ArrayList<>();
        for (String l : lines) {
            ParsedLine p = parse(l);
            if (p != null) {
                out.add(p);
            }
        }
        return out;
    }

    /** The parsed line, or null for headers, signatures and lines without a medicine-like word. */
    public static ParsedLine parse(String raw) {
        if (raw == null) {
            return null;
        }
        String original = raw.replaceAll("\\s+", " ").trim();
        String s = NUMBERING.matcher(original).replaceFirst("");
        s = RX_MARK.matcher(s).replaceFirst("");
        if (s.isBlank() || HEADER.matcher(s).find()) {
            return null;
        }
        s = FORM_PREFIX.matcher(s).replaceFirst("");

        Integer quantity = null;
        Matcher q = QTY_EXPLICIT.matcher(s);
        if (q.find()) {
            quantity = Integer.parseInt(q.group(1));
            s = s.substring(0, q.start()) + " " + s.substring(q.end());
        } else {
            Matcher packs = QTY_PACKS.matcher(s);
            if (packs.find()) {
                quantity = Integer.parseInt(packs.group(1));
                s = s.substring(0, packs.start()) + " " + s.substring(packs.end());
            }
        }

        String duration = null;
        Matcher d = DURATION.matcher(s);
        if (d.find()) {
            String unit = d.group(2).toLowerCase(Locale.ROOT);
            String word = unit.startsWith("d") ? "day" : unit.startsWith("w") ? "week" : "month";
            int n = Integer.parseInt(d.group(1));
            duration = n + " " + word + (n == 1 ? "" : "s");
            s = s.substring(0, d.start()) + " " + s.substring(d.end());
        }

        List<String> dosage = new ArrayList<>();
        Matcher sched = SCHEDULE.matcher(s);
        if (sched.find()) {
            dosage.add(sched.group().replaceAll("\\s", ""));
            s = sched.replaceAll(" ");
        }
        Matcher freq = FREQUENCY.matcher(s);
        while (freq.find()) {
            dosage.add(freq.group(1).toLowerCase(Locale.ROOT));
        }
        s = FREQUENCY.matcher(s).replaceAll(" ");

        String strength = null;
        Matcher st = STRENGTH.matcher(s);
        if (st.find()) {
            String unit = switch (st.group(2).toLowerCase(Locale.ROOT)) {
                case "µg", "mcg" -> " mcg";
                case "g", "gm" -> " g";
                case "ml" -> " ml";
                case "iu" -> " IU";
                case "%" -> "%";
                default -> " mg";
            };
            strength = st.group(1) + unit;
            s = s.substring(0, st.start()) + " " + s.substring(st.end());
        }

        String name = s.replaceAll("[\\[\\](){}:;,=_|~]+", " ").replaceAll("\\s-\\s|\\s-$|^-\\s", " ")
                .replaceAll("\\s+", " ").trim();
        if (strength == null) {
            Matcher bare = BARE_STRENGTH.matcher(name);
            if (bare.matches() && !bare.group(1).matches("(?i).*\\b(x|qty|no)\\.?$")
                    && Double.parseDouble(bare.group(2)) >= MIN_BARE_STRENGTH) {
                strength = bare.group(2) + " mg";
                name = bare.group(1).trim();
            }
        }
        if (quantity == null) {
            // "Cetirizine x 2", "2 cetirizine": reuse the chat order parser for a plain count.
            Map<String, Object> item = IntentParser.parseItem(name);
            if (item != null && !item.containsKey(IntentParser.NUMBER_MAY_BE_STRENGTH)) {
                Object n = item.get("quantity");
                String parsedName = String.valueOf(item.get("name"));
                if (n instanceof Integer count && count > 1 && !parsedName.equalsIgnoreCase(name)) {
                    quantity = count;
                    name = parsedName;
                }
            }
        }
        name = name.replaceAll("^[^A-Za-z]+|[^A-Za-z0-9%]+$", "").trim();
        if (!name.matches(".*[A-Za-z]{3,}.*")) {
            return null;
        }
        int qty = quantity == null ? 1 : Math.max(1, Math.min(MAX_QTY, quantity));
        return new ParsedLine(original, name, strength, qty, dosage.isEmpty() ? null : String.join(", ", dosage), duration,
                quantity != null);
    }
}
