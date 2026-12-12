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

    @Test
    void routesTrackingReorderSearchAndAdminAnalytics() {
        assertThat(IntentParser.parse("Track my latest order", false).args()).containsEntry("latest", true);
        assertThat(IntentParser.parse("where is ZZP251212ABC123?", false).args())
                .containsEntry("tracking_number", "ZZP251212ABC123");
        assertThat(IntentParser.parse("Reorder last prescription", false).tool()).isEqualTo("reorder_last_order");
        assertThat(IntentParser.parse("Is Cetirizine in stock?", false).args()).containsEntry("query", "Cetirizine");
        assertThat(IntentParser.parse("Order medicines", false).args().get("items")).isEqualTo(List.of());

        assertThat(IntentParser.parse("Run MPI inventory audit", true).args()).containsEntry("job", "inventory");
        assertThat(IntentParser.parse("show sales analytics", true).args()).containsEntry("job", "analytics");
        assertThat(IntentParser.parse("run stock reconciliation", true).args()).containsEntry("job", "reconcile");
        // Customers never reach the admin analytics tool through the parser.
        assertThat(IntentParser.parse("run inventory audit", false).tool()).isNotEqualTo("run_batch_analytics");
    }
}
