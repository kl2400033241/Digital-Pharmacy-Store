package com.zingzing.pharmacy.service.assistant;

import com.zingzing.pharmacy.dto.MedicineDtos.MedicineDto;
import com.zingzing.pharmacy.service.MedicineService;
import org.springframework.stereotype.Component;

import java.util.*;
import java.util.stream.Collectors;

/**
 * Resolves a free-text medicine phrase ("paracetamol 650", "vitamin d3") to
 * catalog entries. Candidates come from the regular catalog search, so only
 * active medicines are ever matched.
 */
@Component
public class MedicineMatcher {

    private static final int THRESHOLD = 30;
    private static final Set<String> NOISE = Set.of("of", "the", "a", "an", "some", "please", "pack", "packs",
            "medicine", "medicines", "tablet", "tablets", "tab", "tabs", "capsule", "capsules", "for", "me", "my", "and");

    public record Match(MedicineDto best, List<MedicineDto> alternatives, boolean ambiguous) {
    }

    private final MedicineService medicineService;

    public MedicineMatcher(MedicineService medicineService) {
        this.medicineService = medicineService;
    }

    /** Best match for one phrase, or null when nothing scores high enough. */
    public Match resolve(String phrase) {
        String p = normalize(phrase);
        if (p.isBlank()) {
            return null;
        }
        List<Scored> scored = candidates(p).stream()
                .map(m -> new Scored(m, score(p, m)))
                .filter(s -> s.score >= THRESHOLD)
                .sorted(Comparator.comparingInt(Scored::score).reversed().thenComparing(s -> s.medicine.name()))
                .toList();
        if (scored.isEmpty()) {
            return null;
        }
        Scored top = scored.get(0);
        List<MedicineDto> alternatives = scored.stream().skip(1).limit(4).map(Scored::medicine).toList();
        boolean ambiguous = top.score < 85 && scored.size() > 1 && scored.get(1).score >= top.score - 10;
        return new Match(top.medicine, alternatives, ambiguous);
    }

    /** All catalog entries related to a free-text query, best first. */
    public List<MedicineDto> search(String query, String category, boolean inStockOnly, int limit) {
        String p = normalize(query);
        if (p.isBlank()) {
            return medicineService.search(null, category, inStockOnly, false).stream().limit(limit).toList();
        }
        List<MedicineDto> direct = medicineService.search(query.trim(), category, inStockOnly, false);
        if (!direct.isEmpty()) {
            return direct.stream()
                    .sorted(Comparator.comparingInt((MedicineDto m) -> score(p, m)).reversed())
                    .limit(limit).toList();
        }
        return candidates(p).stream()
                .filter(m -> category == null || category.isBlank() || m.category().equalsIgnoreCase(category.trim()))
                .filter(m -> !inStockOnly || m.stockQuantity() > 0)
                .map(m -> new Scored(m, score(p, m)))
                .filter(s -> s.score >= THRESHOLD)
                .sorted(Comparator.comparingInt(Scored::score).reversed())
                .limit(limit).map(Scored::medicine).toList();
    }

    private record Scored(MedicineDto medicine, int score) {
    }

    private List<MedicineDto> candidates(String normalizedPhrase) {
        Map<Long, MedicineDto> found = new LinkedHashMap<>();
        medicineService.search(normalizedPhrase, null, false, false).forEach(m -> found.put(m.id(), m));
        for (String token : tokens(normalizedPhrase)) {
            if (token.length() >= 3 && !token.chars().allMatch(Character::isDigit)) {
                medicineService.search(token, null, false, false).forEach(m -> found.putIfAbsent(m.id(), m));
            }
        }
        return new ArrayList<>(found.values());
    }

    static int score(String p, MedicineDto m) {
        String name = normalize(m.name());
        String full = normalize(m.name() + " " + Objects.toString(m.strength(), ""));
        String generic = normalize(Objects.toString(m.genericName(), ""));
        if (p.equals(name) || p.equals(full)) {
            return 100;
        }
        int strengthBonus = strengthMatches(p, m.strength()) ? 10 : 0;
        if (p.startsWith(name + " ")) {
            return 85 + strengthBonus;
        }
        if (full.startsWith(p)) {
            return 80 + strengthBonus;
        }
        if (p.contains(name)) {
            return 75 + strengthBonus;
        }
        if (name.contains(p)) {
            return 65;
        }
        if (!generic.isBlank() && (generic.equals(p) || generic.startsWith(p) || p.startsWith(generic))) {
            return 60 + strengthBonus;
        }
        Set<String> want = tokens(p);
        if (want.isEmpty()) {
            return 0;
        }
        Set<String> have = tokens(full + " " + generic + " " + normalize(m.category()));
        long hits = want.stream().filter(t -> have.contains(t)
                || (t.length() >= 4 && have.stream().anyMatch(h -> h.startsWith(t)))).count();
        return (int) (hits * 55 / want.size()) + strengthBonus;
    }

    private static boolean strengthMatches(String phrase, String strength) {
        if (strength == null) {
            return false;
        }
        String digits = strength.replaceAll("[^0-9]", "");
        return !digits.isEmpty() && Arrays.asList(phrase.split(" ")).contains(digits);
    }

    static String normalize(String s) {
        if (s == null) {
            return "";
        }
        return s.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9%]+", " ").trim().replaceAll("\\s+", " ");
    }

    static Set<String> tokens(String normalized) {
        return Arrays.stream(normalized.split(" "))
                .filter(t -> !t.isBlank() && !NOISE.contains(t))
                .collect(Collectors.toCollection(LinkedHashSet::new));
    }
}
