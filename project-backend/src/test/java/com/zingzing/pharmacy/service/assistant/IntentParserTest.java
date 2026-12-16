package com.zingzing.pharmacy.service.assistant;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class IntentParserTest {

    @Test
    void parsesQuantitiesUnitsAndMultipleItems() {
        IntentParser.Intent intent = IntentParser.parse("Order 2 strips of Paracetamol and 1 Vitamin D3", false);
        assertThat(intent.tool()).isEqualTo("preview_order");
        assertThat(intent.args().get("items")).isEqualTo(List.of(
                Map.of("name", "Paracetamol", "quantity", 2),
                Map.of("name", "Vitamin D3", "quantity", 1)));
    }

    @Test
    void numberWordsArticlesAndTrailingMultipliers() {
        assertThat(IntentParser.parseItems("three bottles of Cough Syrup, an Amoxicillin, Cetirizine x 4")).isEqualTo(List.of(
                Map.of("name", "Cough Syrup", "quantity", 3),
                Map.of("name", "Amoxicillin", "quantity", 1),
                Map.of("name", "Cetirizine", "quantity", 4)));
        // A name starting with "a" is not mistaken for a quantity.
        assertThat(IntentParser.parseItems("Amlodipine")).isEqualTo(List.of(Map.of("name", "Amlodipine", "quantity", 1)));
    }

    private static Map<String, Object> item(String name, int quantity) {
        return Map.of("name", name, "quantity", quantity);
    }

    private static Map<String, Object> maybeStrength(String name, int quantity) {
        return Map.of("name", name, "quantity", quantity, IntentParser.NUMBER_MAY_BE_STRENGTH, true);
    }

    @Test
    void leadingQuantitiesDigitsAndWordsForMultiWordItems() {
        assertThat(IntentParser.parseItems("2 oral rehydration salts")).containsExactly(item("oral rehydration salts", 2));
        assertThat(IntentParser.parseItems("two pulse oximeters")).containsExactly(item("pulse oximeters", 2));
        assertThat(IntentParser.parseItems("3x cetirizine")).containsExactly(item("cetirizine", 3));
        assertThat(IntentParser.parseItems("4 x adhesive bandages")).containsExactly(item("adhesive bandages", 4));
        assertThat(IntentParser.parseItems("a couple of digital thermometers")).containsExactly(item("digital thermometers", 2));
        assertThat(IntentParser.parseItems("5 sachets of ors")).containsExactly(item("ors", 5));
    }

    @Test
    void explicitMultipliers() {
        assertThat(IntentParser.parseItems("saline nasal spray * 2")).containsExactly(item("saline nasal spray", 2));
        assertThat(IntentParser.parseItems("saline nasal spray*2")).containsExactly(item("saline nasal spray", 2));
        assertThat(IntentParser.parseItems("cetirizine x 3")).containsExactly(item("cetirizine", 3));
        assertThat(IntentParser.parseItems("cetirizine x3")).containsExactly(item("cetirizine", 3));
        assertThat(IntentParser.parseItems("cetirizine × 3")).containsExactly(item("cetirizine", 3));
        assertThat(IntentParser.parseItems("vitamin c chewable qty 4")).containsExactly(item("vitamin c chewable", 4));
    }

    @Test
    void trailingBareQuantitiesAreCountsFlaggedWhenTheyMightBeAStrength() {
        assertThat(IntentParser.parse("order cetirizine 2", false).args().get("items"))
                .isEqualTo(List.of(maybeStrength("cetirizine", 2)));
        assertThat(IntentParser.parse("order ibuprofen 3", false).args().get("items"))
                .isEqualTo(List.of(maybeStrength("ibuprofen", 3)));
        assertThat(IntentParser.parse("order cough syrup 2", false).args().get("items"))
                .isEqualTo(List.of(maybeStrength("cough syrup", 2)));
        // After a dosage the trailing number can only be a count.
        assertThat(IntentParser.parse("order paracetamol 650 mg 2", false).args().get("items"))
                .isEqualTo(List.of(item("paracetamol 650 mg", 2)));
        assertThat(IntentParser.parse("order paracetamol 650mg 2", false).args().get("items"))
                .isEqualTo(List.of(item("paracetamol 650mg", 2)));
        assertThat(IntentParser.parse("order diclofenac gel 1% w/w 2", false).args().get("items"))
                .isEqualTo(List.of(item("diclofenac gel 1% w/w", 2)));
        // With a leading count, a trailing bare number is the strength.
        assertThat(IntentParser.parseItems("2 cetirizine 10")).containsExactly(item("cetirizine 10", 2));
    }

    @Test
    void dosageStrengthAndPackTokensAreNeverCounts() {
        assertThat(IntentParser.parseItems("paracetamol 650 mg")).containsExactly(item("paracetamol 650 mg", 1));
        assertThat(IntentParser.parseItems("paracetamol 650")).containsExactly(item("paracetamol 650", 1)); // above any count
        assertThat(IntentParser.parseItems("650 mg paracetamol")).containsExactly(item("650 mg paracetamol", 1));
        assertThat(IntentParser.parseItems("vitamin d3 60000 iu")).containsExactly(item("vitamin d3 60000 iu", 1));
        assertThat(IntentParser.parseItems("ors 21 g sachet")).containsExactly(item("ors 21 g sachet", 1));
        assertThat(IntentParser.parseItems("adhesive bandages pack of 20")).containsExactly(item("adhesive bandages pack of 20", 1));
        assertThat(IntentParser.parseItems("glucometer test strips 50 strips")).containsExactly(item("glucometer test strips 50 strips", 1));
        assertThat(IntentParser.parseItems("pulse oximeter 1 unit")).containsExactly(item("pulse oximeter 1 unit", 1));
        assertThat(IntentParser.parseItems("saline nasal spray 20 ml * 2")).containsExactly(item("saline nasal spray 20 ml", 2));
        assertThat(IntentParser.parseItems("2 strips of paracetamol 650 mg")).containsExactly(item("paracetamol 650 mg", 2));
        assertThat(IntentParser.parseItems("2")).isEmpty();
    }

    @Test
    void mixedOrderAcrossTheCatalog() {
        IntentParser.Intent intent = IntentParser.parse(
                "Please order 2 oral rehydration salts, two pulse oximeters, saline nasal spray * 2, cetirizine x 3, "
                        + "cough syrup 2 and paracetamol 650 mg 2", false);
        assertThat(intent.tool()).isEqualTo("preview_order");
        assertThat(intent.args().get("items")).isEqualTo(List.of(
                item("oral rehydration salts", 2),
                item("pulse oximeters", 2),
                item("saline nasal spray", 2),
                item("cetirizine", 3),
                maybeStrength("cough syrup", 2),
                item("paracetamol 650 mg", 2)));
    }

    @Test
    void routesTrackingReorderSearchAndAdminAnalytics() {
        assertThat(IntentParser.parse("Track my latest order", false).args()).containsEntry("latest", true);
        assertThat(IntentParser.parse("where is ZZP251212ABC123?", false).args())
                .containsEntry("tracking_number", "ZZP251212ABC123");
        assertThat(IntentParser.parse("Reorder last prescription", false).tool()).isEqualTo("reorder_last_order");
        assertThat(IntentParser.parse("Is Cetirizine in stock?", false).args()).containsEntry("query", "Cetirizine");
        assertThat(IntentParser.parse("Order medicines", false).args().get("items")).isEqualTo(List.of());

        assertThat(IntentParser.parse("Run inventory audit", true).tool()).isEqualTo("inventory_audit");
        assertThat(IntentParser.parse("check low stock forecast", true).tool()).isEqualTo("inventory_audit");
        assertThat(IntentParser.parse("show sales analytics", true).tool()).isEqualTo("sales_analytics");
        assertThat(IntentParser.parse("what's our revenue?", true).tool()).isEqualTo("sales_analytics");
        assertThat(IntentParser.parse("run stock reconciliation", true).tool()).isEqualTo("stock_reconciliation");
        assertThat(IntentParser.parse("Show LLM metrics & alerts", true).tool()).isEqualTo("llm_insights");
        assertThat(IntentParser.parse("model performance please", true).tool()).isEqualTo("llm_insights");
        // Customers never reach the admin tools through the parser.
        for (String admin : List.of("run inventory audit", "show sales analytics", "Show LLM metrics & alerts")) {
            assertThat(IntentParser.parse(admin, false).tool())
                    .isNotIn("inventory_audit", "sales_analytics", "stock_reconciliation", "llm_insights");
        }
    }
}
