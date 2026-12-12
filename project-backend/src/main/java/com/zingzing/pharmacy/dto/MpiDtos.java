package com.zingzing.pharmacy.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.JsonNode;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;

import java.time.Instant;
import java.util.List;
import java.util.Locale;

public final class MpiDtos {

    private MpiDtos() {
    }

    /** Batch jobs the MPI runner supports. */
    public enum MpiJob {
        INVENTORY, ANALYTICS, RECONCILE, ALL;

        public String cliName() {
            return name().toLowerCase(Locale.ROOT);
        }

        public static MpiJob parse(String value) {
            if (value == null || value.isBlank()) {
                return ALL;
            }
            String v = value.trim().toUpperCase(Locale.ROOT);
            return switch (v) {
                case "INVENTORY", "AUDIT", "LOW_STOCK", "RESTOCK", "FORECAST" -> INVENTORY;
                case "ANALYTICS", "SALES", "REVENUE", "ORDERS" -> ANALYTICS;
                case "RECONCILE", "RECONCILIATION", "CONSISTENCY" -> RECONCILE;
                default -> ALL;
            };
        }
    }

    public record MpiRunRequest(MpiJob job,
                                @Min(value = 1, message = "At least 1 rank")
                                @Max(value = 32, message = "At most 32 ranks") Integer ranks) {
    }

    public record MpiRuntimeDto(boolean enabled, boolean available, String unavailableReason, String launcher,
                                String python, String script, int defaultRanks, int maxRanks, boolean running,
                                Instant lastRunAt) {
    }

    /**
     * One completed run: rank telemetry and aggregated results come straight from
     * rank 0's JSON report; the rest is measured by the backend.
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record MpiRunDto(MpiJob job, int ranks, boolean ok, int exitCode, long wallTimeMs, Double workerElapsedMs,
                            Instant startedAt, String triggeredBy, String command, JsonNode database,
                            JsonNode rankTelemetry, JsonNode results, JsonNode errors, String error,
                            List<String> logs) {
    }
}
