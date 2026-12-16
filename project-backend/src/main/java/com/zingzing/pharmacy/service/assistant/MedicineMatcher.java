package com.zingzing.pharmacy.service.assistant;

import com.zingzing.pharmacy.dto.MedicineDtos.MedicineDto;
import com.zingzing.pharmacy.service.MedicineService;
import org.springframework.stereotype.Component;

import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Resolves free-text medicine phrases against the live catalog (name, generic name,
 * category and manufacturer). Matching is generic: phrases and catalog fields are
 * normalized into singular tokens with dosage and pack words removed, a small table
 * expands common shorthand, and candidates are ranked in tiers so exact and
 * full-phrase matches always beat partial token overlap. Candidates come from the
 * regular catalog search, so only active medicines are ever matched.
 */
@Component
public class MedicineMatcher {

    static final int THRESHOLD = 35;
    static final int CONFIDENT = 85;
    private static final int AMBIGUITY_MARGIN = 8;

    /** Words that describe packaging, dosage or politeness, never which medicine is meant. */
    private static final Set<String> NOISE = Set.of("of", "the", "a", "an", "some", "please", "for", "me", "my", "and",
            "with", "in", "pack", "packet", "box", "bottle", "strip", "tube", "sachet", "unit", "piece", "pc", "pcs",
            "tablet", "tab", "capsule", "cap", "vial", "medicine", "medication", "drug",
            "mg", "mcg", "ug", "g", "gm", "gram", "kg", "ml", "l", "ltr", "litre", "liter", "iu", "w", "v", "x");

    /** Common shorthand, applied to whole words of the query only. */
    private static final Map<String, String> ALIASES = Map.ofEntries(
            Map.entry("ors", "oral rehydration salts"),
            Map.entry("spo2", "pulse oximeter"),
            Map.entry("sp02", "pulse oximeter"),
            Map.entry("pulse ox", "pulse oximeter"),
            Map.entry("oximetre", "oximeter"),
            Map.entry("thermometre", "thermometer"),
            Map.entry("glucose strips", "glucometer test strips"),
            Map.entry("sugar strips", "glucometer test strips"),
            Map.entry("sugar test strips", "glucometer test strips"),
            Map.entry("band aid", "adhesive bandages"),
            Map.entry("bandaid", "adhesive bandages"),
            Map.entry("plaster", "adhesive bandages"),
            Map.entry("plasters", "adhesive bandages"),
            Map.entry("multivit", "multivitamin"),
            Map.entry("vit", "vitamin"),
            Map.entry("pcm", "paracetamol"),
            // Prescription shorthand for generics doctors abbreviate (whole words only).
            Map.entry("cet", "cetirizine"),
            Map.entry("cetriz", "cetirizine"),
            Map.entry("levocet", "levocetirizine"),
            Map.entry("amox", "amoxicillin"),
            Map.entry("amoxy", "amoxicillin"),
            Map.entry("azithro", "azithromycin"),
            Map.entry("atorva", "atorvastatin"),
            Map.entry("amlo", "amlodipine"),
            Map.entry("ibu", "ibuprofen"),
            Map.entry("diclo", "diclofenac"),
            Map.entry("acetaminophen", "paracetamol"),
            Map.entry("cough medicine", "cough syrup"));
    private static final List<Map.Entry<Pattern, String>> ALIAS_PATTERNS = ALIASES.entrySet().stream()
            .sorted(Comparator.comparingInt((Map.Entry<String, String> e) -> e.getKey().length()).reversed())
            .map(e -> Map.entry(Pattern.compile("\\b" + Pattern.quote(e.getKey()) + "\\b"), e.getValue()))
            .toList();
    private static final Pattern NUMBER = Pattern.compile("\\d+(?:\\.\\d+)?");

    public record Match(MedicineDto best, List<MedicineDto> alternatives, boolean ambiguous) {
    }

    private final MedicineService medicineService;

    public MedicineMatcher(MedicineService medicineService) {
        this.medicineService = medicineService;
    }

    /** Best match for one phrase, or null when nothing scores high enough. */
    public Match resolve(String phrase) {
        Query q = Query.of(phrase);
        if (q.words.isEmpty()) {
            return null;
        }
        List<Scored> scored = rank(q, candidates(q));
        if (scored.isEmpty()) {
            return null;
        }
        Scored top = scored.get(0);
        List<MedicineDto> alternatives = scored.stream().skip(1).limit(4).map(Scored::medicine).toList();
        boolean ambiguous = top.score < CONFIDENT && scored.size() > 1
                && scored.get(1).score >= top.score - AMBIGUITY_MARGIN;
        return new Match(top.medicine, alternatives, ambiguous);
    }

    /** Catalog entries related to a free-text query, best first. */
    public List<MedicineDto> search(String query, String category, boolean inStockOnly, int limit) {
        Query q = Query.of(query);
        if (q.words.isEmpty()) {
            return medicineService.search(null, category, inStockOnly, false).stream().limit(limit).toList();
        }
        Map<Long, MedicineDto> pool = new LinkedHashMap<>();
        medicineService.search(query.trim(), null, false, false).forEach(m -> pool.put(m.id(), m));
        candidates(q).forEach(m -> pool.putIfAbsent(m.id(), m));
        return rank(q, pool.values()).stream()
                .map(Scored::medicine)
                .filter(m -> category == null || category.isBlank() || "all".equalsIgnoreCase(category)
                        || m.category().equalsIgnoreCase(category.trim()))
                .filter(m -> !inStockOnly || m.stockQuantity() > 0)
                .limit(limit).toList();
    }

    private record Scored(MedicineDto medicine, int score) {
    }

    private static List<Scored> rank(Query q, Collection<MedicineDto> pool) {
        return pool.stream()
                .map(m -> new Scored(m, score(q, m)))
                .filter(s -> s.score >= THRESHOLD)
                .sorted(Comparator.comparingInt(Scored::score).reversed()
                        .thenComparing(s -> s.medicine.name().length())
                        .thenComparing(s -> s.medicine.name()))
                .toList();
    }

    /** Catalog search per word (raw and singular), so plurals and partial phrases still find candidates. */
    private List<MedicineDto> candidates(Query q) {
        Map<Long, MedicineDto> found = new LinkedHashMap<>();
        Set<String> terms = new LinkedHashSet<>();
        terms.add(q.expanded);
        terms.addAll(q.rawWords);
        terms.addAll(q.words);
        for (String term : terms) {
            boolean usable = term.length() >= 3 || (term.length() == 2 && term.chars().anyMatch(Character::isDigit));
            if (usable && !NOISE.contains(term)) {
                medicineService.search(term, null, false, false).forEach(m -> found.putIfAbsent(m.id(), m));
            }
        }
        return new ArrayList<>(found.values());
    }

    // ---------- scoring ----------

    /** A query broken into singular, noise-free words plus the numbers it mentions. */
    static final class Query {
        final String expanded;
        final List<String> rawWords;
        final List<String> words;
        final List<String> numbers;

        private Query(String expanded, List<String> rawWords, List<String> words, List<String> numbers) {
            this.expanded = expanded;
            this.rawWords = rawWords;
            this.words = words;
            this.numbers = numbers;
        }

        static Query of(String phrase) {
            String normalized = normalize(phrase);
            String expanded = expandAliases(normalized);
            List<String> raw = new ArrayList<>();
            List<String> numbers = new ArrayList<>();
            for (String t : expanded.split(" ")) {
                if (t.isBlank()) {
                    continue;
                }
                if (NUMBER.matcher(t).matches()) {
                    numbers.add(t);
                } else if (!NOISE.contains(t) && !NOISE.contains(singular(t))) {
                    raw.add(t);
                }
            }
            return new Query(expanded, raw, raw.stream().map(MedicineMatcher::singular).toList(), numbers);
        }
    }

    static int score(String phrase, MedicineDto m) {
        return score(Query.of(phrase), m);
    }

    static int score(Query q, MedicineDto m) {
        if (q.words.isEmpty()) {
            return 0;
        }
        List<String> name = words(m.name());
        List<String> generic = words(m.genericName());
        Set<String> everything = new LinkedHashSet<>(name);
        everything.addAll(generic);
        everything.addAll(words(m.category()));
        everything.addAll(words(m.manufacturer()));
        int strength = strengthAdjustment(q.numbers, m.strength());

        if (q.words.equals(name)) {
            return 100 + Math.min(0, strength);                         // "pulse oximeters", "ors", "vitamin d3"
        }
        if (!generic.isEmpty() && q.words.equals(generic)) {
            return 92 + strength;                                       // "cholecalciferol"
        }
        if (containsAll(q.words, name)) {
            return 85 + strength;                                       // "paracetamol 650 mg tablets"
        }
        if (allFound(q.words, name)) {
            int coverage = (int) Math.round(10.0 * q.words.size() / name.size());
            return 75 + coverage + (isContiguous(q.words, name) ? 2 : 0) + strength; // "nasal spray", "vitamin c"
        }
        if (allFound(q.words, everything)) {
            return 62 + strength;                                       // generic, category or maker words
        }
        long hits = q.words.stream().filter(w -> found(w, everything)).count();
        return (int) (hits * 55 / q.words.size()) + strength;
    }

    /** +10 when the query names the medicine's strength, -10 when it names a different one. */
    private static int strengthAdjustment(List<String> queryNumbers, String strength) {
        if (queryNumbers.isEmpty() || strength == null) {
            return 0;
        }
        Set<String> available = new HashSet<>();
        Matcher m = NUMBER.matcher(strength);
        while (m.find()) {
            available.add(m.group());
        }
        return queryNumbers.stream().anyMatch(available::contains) ? 10 : -10;
    }

    private static boolean containsAll(List<String> query, List<String> name) {
        return !name.isEmpty() && name.stream().allMatch(n -> query.contains(n));
    }

    private static boolean allFound(List<String> query, Collection<String> haystack) {
        return query.stream().allMatch(w -> found(w, haystack));
    }

    private static boolean found(String word, Collection<String> haystack) {
        return haystack.stream().anyMatch(h -> tokenMatches(word, h));
    }

    /** Exact, a prefix of 4+ letters ("paracet"), or a letter before a number ("d" for "d3"). */
    static boolean tokenMatches(String word, String candidate) {
        if (word.equals(candidate)) {
            return true;
        }
        if (word.length() >= 4 && candidate.startsWith(word)) {
            return true;
        }
        return word.length() <= 2 && candidate.length() > word.length() && candidate.startsWith(word)
                && candidate.substring(word.length()).chars().allMatch(Character::isDigit);
    }

    private static boolean isContiguous(List<String> query, List<String> name) {
        return Collections.indexOfSubList(name, query) >= 0;
    }

    // ---------- text helpers ----------

    static List<String> words(String text) {
        return Arrays.stream(normalize(text).split(" "))
                .filter(t -> !t.isBlank() && !NUMBER.matcher(t).matches())
                .map(MedicineMatcher::singular)
                .filter(t -> !NOISE.contains(t))
                .toList();
    }

    static String normalize(String s) {
        if (s == null) {
            return "";
        }
        return s.toLowerCase(Locale.ROOT)
                .replaceAll("(\\d)([a-z%])", "$1 $2")      // "650mg" -> "650 mg"
                .replaceAll("[^a-z0-9.%]+", " ")
                .replaceAll("(?<!\\d)\\.|\\.(?!\\d)", " ")
                .trim().replaceAll("\\s+", " ");
    }

    private static String expandAliases(String normalized) {
        String s = normalized;
        for (Map.Entry<Pattern, String> alias : ALIAS_PATTERNS) {
            s = alias.getKey().matcher(s).replaceAll(Matcher.quoteReplacement(alias.getValue()));
        }
        return s;
    }

    /** Light English singularization: salts -> salt, oximeters -> oximeter, boxes -> box, remedies -> remedy. */
    static String singular(String w) {
        if (w.length() > 4 && w.endsWith("ies")) {
            return w.substring(0, w.length() - 3) + "y";
        }
        if (w.length() > 4 && (w.endsWith("ches") || w.endsWith("shes") || w.endsWith("xes") || w.endsWith("sses"))) {
            return w.substring(0, w.length() - 2);
        }
        if (w.length() > 3 && w.endsWith("s") && !w.endsWith("ss") && !w.endsWith("us") && !w.endsWith("is")) {
            return w.substring(0, w.length() - 1);
        }
        return w;
    }

    static Set<String> tokens(String text) {
        return words(text).stream().collect(Collectors.toCollection(LinkedHashSet::new));
    }
}
