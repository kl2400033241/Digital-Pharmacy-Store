package com.zingzing.pharmacy.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.zingzing.pharmacy.observability.LlmStatus;
import com.zingzing.pharmacy.observability.LlmTask;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.time.Instant;
import java.util.List;
import java.util.Map;

/** LLM telemetry, model comparison and alert views for admins (REST and MCP). */
public final class ObservabilityDtos {

    private ObservabilityDtos() {
    }

    /**
     * One recorded assistant or scan invocation. reason is scrubbed of secrets and personal data.
     * Token counts come from Gemini's usageMetadata and are 0 for Fallback Mode, errors and timeouts.
     * langfuseTraceId is set only when Langfuse export is enabled.
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record LlmCallDto(String id, Instant timestamp, String requestId, String model, LlmTask task, long latencyMs,
                             LlmStatus status, int matchedItems, int unresolvedItems, String reason, String feedback,
                             int inputTokens, int outputTokens, int totalTokens, String langfuseTraceId) {

        /** A call without token usage or trace (Fallback Mode, tests). */
        public LlmCallDto(String id, Instant timestamp, String requestId, String model, LlmTask task, long latencyMs,
                          LlmStatus status, int matchedItems, int unresolvedItems, String reason, String feedback) {
            this(id, timestamp, requestId, model, task, latencyMs, status, matchedItems, unresolvedItems, reason,
                    feedback, 0, 0, 0, null);
        }

        public LlmCallDto withFeedback(String rating) {
            return new LlmCallDto(id, timestamp, requestId, model, task, latencyMs, status, matchedItems,
                    unresolvedItems, reason, rating, inputTokens, outputTokens, totalTokens, langfuseTraceId);
        }

        public LlmCallDto withTraceId(String traceId) {
            return new LlmCallDto(id, timestamp, requestId, model, task, latencyMs, status, matchedItems,
                    unresolvedItems, reason, feedback, inputTokens, outputTokens, totalTokens, traceId);
        }
    }

    public record TaskStats(LlmTask task, long calls, double successRate, double fallbackRate, double errorRate,
                            double avgLatencyMs, long p95LatencyMs, double unresolvedRate, long negativeFeedback,
                            double score, long totalTokens, double avgTotalTokens) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record ModelStats(String model, String label, long calls, double successRate, double fallbackRate,
                             double errorRate, double lowConfidenceRate, double avgLatencyMs, long p95LatencyMs,
                             long matchedItems, long unresolvedItems, double unresolvedRate, long positiveFeedback,
                             long negativeFeedback, Map<LlmStatus, Long> statusCounts, LlmTask bestTask,
                             LlmTask weakTask, List<TaskStats> tasks, long inputTokens, long outputTokens,
                             long totalTokens, double avgTotalTokens) {
    }

    /**
     * Token consumption over every persisted call (llm_call_logs), or over the in-memory window
     * when the database is unavailable. callsWithUsage counts calls that reported usage metadata.
     */
    public record TokenTotals(long calls, long callsWithUsage, long inputTokens, long outputTokens, long totalTokens,
                              double avgTotalTokensPerCall, boolean persisted) {
    }

    /** A recent mistake: a call that failed, matched nothing, left items unresolved or got a thumbs-down. */
    public record Mistake(String callId, Instant timestamp, String model, LlmTask task, LlmStatus status,
                          int unresolvedItems, String reason, String feedback) {
    }

    public record MistakeSummary(long failedCalls, long lowConfidenceCalls, long callsWithUnresolvedItems,
                                 long negativeFeedback, Map<String, Long> byModel, List<Mistake> recent) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record AlertDto(String id, String type, String severity, String model, String task, String message,
                           Instant firstSeenAt, Instant lastSeenAt, int occurrences, boolean acknowledged,
                           String acknowledgedBy, Instant acknowledgedAt) {
    }

    public record Thresholds(int cooldownSeconds, int fallbackWindow, double fallbackRateThreshold,
                             int consecutiveFailures, long highLatencyMs, boolean webhookConfigured) {
    }

    public record Counters(double llmCalls, double alertsTriggered, double prescriptionScans, double ordersCreated,
                           double httpRequests) {
    }

    public record Health(String status, Instant serverTime, long uptimeSeconds, String database) {
    }

    /**
     * recordedCalls counts every persisted call (survives restarts); bufferCapacity is the size of the
     * most-recent window the model and mistake statistics are computed over.
     */
    public record TelemetrySummary(long recordedCalls, int bufferCapacity, List<ModelStats> models,
                                   MistakeSummary mistakes, List<AlertDto> activeAlerts, TokenTotals tokens,
                                   boolean persistent) {
    }

    public record ObservabilityDashboard(Health health, Counters counters, Thresholds thresholds,
                                         TelemetrySummary telemetry, List<LlmCallDto> recentCalls) {
    }

    /** Thumbs up / down on one assistant reply or scan, identified by its telemetry id. */
    public record FeedbackRequest(@NotBlank(message = "callId is required") @Size(max = 64) String callId,
                                  @NotBlank @Pattern(regexp = "(?i)up|down", message = "rating must be up or down")
                                  String rating,
                                  @Size(max = 300, message = "Comment is too long") String comment) {
    }
}
