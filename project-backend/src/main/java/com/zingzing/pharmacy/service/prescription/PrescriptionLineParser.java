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

    public record ParsedLine(String line, String name, String strength, int quantity, String dosage, String duration) {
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
            "(?i)^(?:tab|tabs|tablet|cap|caps|capsule|syp|syr|inj|oint|susp|sol|drops?)\\b\\.?\\s+(?=\\S)");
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

    private PrescriptionLineParser() {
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
        return new ParsedLine(original, name, strength, qty, dosage.isEmpty() ? null : String.join(", ", dosage), duration);
    }
}
