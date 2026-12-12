package com.zingzing.pharmacy.service.assistant;

import com.zingzing.pharmacy.dto.MedicineDtos.MedicineDto;
import com.zingzing.pharmacy.service.MedicineService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Matching against a full catalog, with the catalog search stubbed by a plain substring filter. */
class MedicineMatcherTest {

    private static final AtomicLong IDS = new AtomicLong();
    private static final List<MedicineDto> CATALOG = List.of(
            med("Paracetamol", "Acetaminophen", "Pain Relief", "650 mg", 240, false),
            med("Ibuprofen", "Ibuprofen", "Pain Relief", "400 mg", 180, false),
            med("Diclofenac Gel", "Diclofenac Diethylamine", "Pain Relief", "1% w/w", 8, false),
            med("Cetirizine", "Cetirizine Hydrochloride", "Allergy", "10 mg", 300, false),
            med("Levocetirizine", "Levocetirizine", "Allergy", "5 mg", 6, false),
            med("Amoxicillin", "Amoxicillin Trihydrate", "Antibiotics", "500 mg", 120, true),
            med("Glucometer Test Strips", "Blood Glucose Strips", "Diabetes Care", "50 strips", 40, false),
            med("Atorvastatin", "Atorvastatin Calcium", "Heart Care", "10 mg", 0, true),
            med("Vitamin D3", "Cholecalciferol", "Vitamins & Supplements", "60000 IU", 160, false),
            med("Multivitamin Daily", "Multivitamin & Minerals", "Vitamins & Supplements", "1 tablet/day", 90, false),
            med("Vitamin C Chewable", "Ascorbic Acid", "Vitamins & Supplements", "500 mg", 9, false),
            med("Oral Rehydration Salts", "ORS (WHO formula)", "Digestive Health", "21 g sachet", 300, false),
            med("Cough Syrup", "Dextromethorphan + Chlorpheniramine", "Cold & Cough", "100 ml", 90, false),
            med("Saline Nasal Spray", "Sodium Chloride 0.65%", "Cold & Cough", "20 ml", 70, false),
            med("Adhesive Bandages", "Sterile Strips", "First Aid", "Pack of 20", 200, false),
            med("Digital Thermometer", "Clinical Thermometer", "Devices", "1 unit", 35, false),
            med("Pulse Oximeter", "Fingertip SpO2 Monitor", "Devices", "1 unit", 4, false));

    private MedicineMatcher matcher;

    private static MedicineDto med(String name, String generic, String category, String strength, int stock, boolean rx) {
        String status = stock <= 0 ? "OUT_OF_STOCK" : stock <= 10 ? "LOW_STOCK" : "IN_STOCK";
        return new MedicineDto(IDS.incrementAndGet(), name, generic, "Test Labs", category, "Form", strength, "",
                new BigDecimal("10.00"), stock, 10, status, rx, true, Instant.EPOCH);
    }

    @BeforeEach
    void setUp() {
        MedicineService service = mock(MedicineService.class);
        when(service.search(any(), any(), anyBoolean(), anyBoolean())).thenAnswer(inv -> {
            String term = inv.getArgument(0);
            if (term == null || term.isBlank()) {
                return CATALOG;
            }
            String t = term.toLowerCase(Locale.ROOT);
            return CATALOG.stream().filter(m -> (m.name() + " " + m.genericName() + " " + m.manufacturer() + " "
                    + m.category()).toLowerCase(Locale.ROOT).contains(t)).toList();
        });
        matcher = new MedicineMatcher(service);
    }

    @ParameterizedTest(name = "\"{0}\" -> {1}")
    @CsvSource({
            "ors, Oral Rehydration Salts",
            "oral rehydration salts, Oral Rehydration Salts",
            "ors 21 g sachet, Oral Rehydration Salts",
            "spo2, Pulse Oximeter",
            "oximeter, Pulse Oximeter",
            "pulse oximeters, Pulse Oximeter",
            "nasal spray, Saline Nasal Spray",
            "thermometer, Digital Thermometer",
            "test strips, Glucometer Test Strips",
            "glucometer test strips 50 strips, Glucometer Test Strips",
            "vitamin c, Vitamin C Chewable",
            "vitamin d, Vitamin D3",
            "vitamin d3, Vitamin D3",
            "vitamin d3 60000 iu, Vitamin D3",
            "bandage, Adhesive Bandages",
            "bandages, Adhesive Bandages",
            "adhesive bandages pack of 20, Adhesive Bandages",
            "cetirizine, Cetirizine",
            "levocetirizine, Levocetirizine",
            "paracetamol 650 mg, Paracetamol",
            "paracetamol 650mg tablets, Paracetamol",
            "acetaminophen, Paracetamol",
            "cholecalciferol, Vitamin D3",
            "cough syrup, Cough Syrup",
            "amoxicillin, Amoxicillin",
            "atorvastatin, Atorvastatin",
            "multivitamin, Multivitamin Daily",
            "diclofenac gel 1% w/w, Diclofenac Gel"
    })
    void resolvesShorthandPluralsAndPartialNamesAcrossTheCatalog(String phrase, String expected) {
        MedicineMatcher.Match match = matcher.resolve(phrase);
        assertThat(match).as(phrase).isNotNull();
        assertThat(match.best().name()).as(phrase).isEqualTo(expected);
        assertThat(match.ambiguous()).as(phrase + " should be unambiguous").isFalse();
    }

    @Test
    void vagueWordsAreAmbiguousAndOfferTheCandidates() {
        MedicineMatcher.Match vitamin = matcher.resolve("vitamin");
        assertThat(vitamin.ambiguous()).isTrue();
        assertThat(List.of(vitamin.best().name(), vitamin.alternatives().get(0).name()))
                .containsExactlyInAnyOrder("Vitamin D3", "Vitamin C Chewable");
    }

    @Test
    void unknownPhrasesDoNotMatch() {
        assertThat(matcher.resolve("insulin pen")).isNull();
        assertThat(matcher.resolve("of the")).isNull();
    }

    @Test
    void exactAndFullPhraseMatchesOutrankPartialOverlap() {
        MedicineDto cetirizine = CATALOG.get(3);
        MedicineDto levocetirizine = CATALOG.get(4);
        assertThat(MedicineMatcher.score("cetirizine", cetirizine)).isEqualTo(100);
        assertThat(MedicineMatcher.score("cetirizine", levocetirizine)).isLessThan(MedicineMatcher.THRESHOLD);

        MedicineDto nasal = CATALOG.get(13);
        MedicineDto cough = CATALOG.get(12);
        assertThat(MedicineMatcher.score("saline nasal spray", nasal)).isEqualTo(100);
        assertThat(MedicineMatcher.score("nasal spray", nasal))
                .isGreaterThan(MedicineMatcher.score("nasal spray", cough))
                .isLessThan(100);

        // The right strength ranks above a wrong one for the same medicine.
        MedicineDto paracetamol = CATALOG.get(0);
        assertThat(MedicineMatcher.score("paracetamol 650", paracetamol))
                .isGreaterThan(MedicineMatcher.score("paracetamol 500", paracetamol));
    }

    @Test
    void searchRanksBestMatchFirstAndCoversCategories() {
        assertThat(matcher.search("oximeters", null, false, 5)).extracting(MedicineDto::name).first().isEqualTo("Pulse Oximeter");
        assertThat(matcher.search("vitamin c", null, false, 5)).extracting(MedicineDto::name).first().isEqualTo("Vitamin C Chewable");
        assertThat(matcher.search("pain relief", null, false, 10)).extracting(MedicineDto::name)
                .contains("Paracetamol", "Ibuprofen", "Diclofenac Gel");
        assertThat(matcher.search("allergy", null, true, 10)).extracting(MedicineDto::name)
                .containsExactlyInAnyOrder("Cetirizine", "Levocetirizine");
    }

    @Test
    void singularization() {
        assertThat(MedicineMatcher.singular("salts")).isEqualTo("salt");
        assertThat(MedicineMatcher.singular("oximeters")).isEqualTo("oximeter");
        assertThat(MedicineMatcher.singular("bandages")).isEqualTo("bandage");
        assertThat(MedicineMatcher.singular("remedies")).isEqualTo("remedy");
        assertThat(MedicineMatcher.singular("boxes")).isEqualTo("box");
        assertThat(MedicineMatcher.singular("glass")).isEqualTo("glass");
        assertThat(MedicineMatcher.singular("plus")).isEqualTo("plus");
    }
}
