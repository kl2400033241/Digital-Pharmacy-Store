package com.zingzing.pharmacy.observability;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zingzing.pharmacy.config.AppProperties;
import com.zingzing.pharmacy.dto.ObservabilityDtos.LlmCallDto;
import com.zingzing.pharmacy.dto.ObservabilityDtos.ModelStats;
import com.zingzing.pharmacy.dto.ObservabilityDtos.TaskStats;
import com.zingzing.pharmacy.dto.ObservabilityDtos.TelemetrySummary;
import com.zingzing.pharmacy.exception.ApiException;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class LlmTelemetryServiceTest {

    private SimpleMeterRegistry meters;
    private AlertService alerts;
    private LlmTelemetryService telemetry;

    @BeforeEach
    void setUp() {
        meters = new SimpleMeterRegistry();
        AppProperties props = new AppProperties(null, null, null, null, null,
                new AppProperties.Alerts("", 300, 10, 0.3, 3, 5000));
        alerts = new AlertService(props, meters, new ObjectMapper());
        telemetry = new LlmTelemetryService(meters, alerts, new ObjectMapper().findAndRegisterModules());
    }

    @Test
    void recordsCallsWithRequestIdScrubbedReasonAndMetrics() {
        MDC.put(LlmTelemetryService.MDC_REQUEST_ID, "req-12345678");
        try {
            LlmCallDto call = telemetry.record("gemini-3.5-flash-lite", LlmTask.SEARCH, 420, LlmStatus.SUCCESS, 1, 0,
                    "x-goog-api-key: AI" + "zaSyA1234567890abcdefghijklmnopqrstu rejected for jane@example.com");
            assertThat(call.requestId()).isEqualTo("req-12345678");
            assertThat(call.reason()).doesNotContain("AIzaSyA1234567890").doesNotContain("jane@example.com");
        } finally {
            MDC.clear();
        }
        assertThat(meters.get("pharmacy.llm.calls").tags("model", "gemini-3.5-flash-lite", "task", "search",
                "status", "SUCCESS").timer().count()).isEqualTo(1);
        assertThat(telemetry.recent(null, null, null, 10)).hasSize(1);
    }

    @Test
    void ringBufferIsBounded() {
        for (int i = 0; i < LlmTelemetryService.CAPACITY + 25; i++) {
            telemetry.record(LlmTelemetryService.BUILT_IN, LlmTask.GENERAL_CHAT, 1, LlmStatus.SUCCESS, 0, 0, null);
        }
        assertThat(telemetry.recent(null, null, null, 10_000)).hasSize(LlmTelemetryService.CAPACITY);
        assertThat(telemetry.totalRecorded()).isEqualTo(LlmTelemetryService.CAPACITY + 25);
    }

    @Test
    void aggregatesStrengthsAndMistakesPerModelAndTask() {
        String flash = "gemini-3.8-flash";
        // Strong at search: fast and always resolved.
        for (int i = 0; i < 4; i++) {
            telemetry.record(flash, LlmTask.SEARCH, 100 + i * 10, LlmStatus.SUCCESS, 1, 0, null);
        }
        // Weak at prescriptions: misreads and one rate limit.
        telemetry.record(flash, LlmTask.PRESCRIPTION_SCAN, 2000, LlmStatus.SUCCESS, 1, 3, "3 lines need review");
        telemetry.record(flash, LlmTask.PRESCRIPTION_SCAN, 1000, LlmStatus.LOW_CONFIDENCE, 0, 2, "matched nothing");
        telemetry.record(flash, LlmTask.PRESCRIPTION_SCAN, 300, LlmStatus.RATE_LIMITED, 0, 0, "HTTP 429");
        LlmCallDto rated = telemetry.record(flash, LlmTask.SEARCH, 140, LlmStatus.SUCCESS, 1, 0, null);
        telemetry.feedback(rated.id(), "down", "wrong medicine", "USER");
        telemetry.record(LlmTelemetryService.BUILT_IN, LlmTask.ORDER_PREVIEW, 5, LlmStatus.FALLBACK, 2, 0, null);

        TelemetrySummary summary = telemetry.summary();
        ModelStats m = summary.models().stream().filter(s -> s.model().equals(flash)).findFirst().orElseThrow();
        assertThat(m.calls()).isEqualTo(8);
        assertThat(m.successRate()).isEqualTo(0.75);           // 6 of 8
        assertThat(m.errorRate()).isEqualTo(0.125);            // the 429
        assertThat(m.lowConfidenceRate()).isEqualTo(0.125);
        assertThat(m.p95LatencyMs()).isEqualTo(2000);
        assertThat(m.unresolvedItems()).isEqualTo(5);
        assertThat(m.negativeFeedback()).isEqualTo(1);
        assertThat(m.bestTask()).isEqualTo(LlmTask.SEARCH);
        assertThat(m.weakTask()).isEqualTo(LlmTask.PRESCRIPTION_SCAN);
        TaskStats scan = m.tasks().stream().filter(t -> t.task() == LlmTask.PRESCRIPTION_SCAN).findFirst().orElseThrow();
        assertThat(scan.unresolvedRate()).isEqualTo(round(5.0 / 6));

        ModelStats builtIn = summary.models().stream().filter(s -> s.model().equals(LlmTelemetryService.BUILT_IN))
                .findFirst().orElseThrow();
        assertThat(builtIn.fallbackRate()).isEqualTo(1.0);

        assertThat(summary.mistakes().failedCalls()).isEqualTo(1);
        assertThat(summary.mistakes().lowConfidenceCalls()).isEqualTo(1);
        assertThat(summary.mistakes().negativeFeedback()).isEqualTo(1);
        assertThat(summary.mistakes().byModel()).containsEntry(flash, 4L);
        assertThat(summary.activeAlerts()).anyMatch(a -> a.type().equals("QUALITY"));

        assertThat(telemetry.recent(flash, LlmStatus.RATE_LIMITED, null, 10)).hasSize(1);
        assertThat(telemetry.recent(null, null, LlmTask.PRESCRIPTION_SCAN, 10)).hasSize(3);
        assertThat(meters.get("pharmacy.llm.feedback").tags("rating", "down").counter().count()).isEqualTo(1);
    }

    @Test
    void feedbackOnUnknownCallIsRejected() {
        assertThatThrownBy(() -> telemetry.feedback("missing", "up", null, "USER")).isInstanceOf(ApiException.class);
    }

    @Test
    void p95UsesNearestRank() {
        List<LlmCallDto> calls = new java.util.ArrayList<>();
        for (int i = 1; i <= 20; i++) {
            calls.add(new LlmCallDto("id" + i, java.time.Instant.now(), null, "m", LlmTask.SEARCH, i * 100L,
                    LlmStatus.SUCCESS, 1, 0, null, null));
        }
        assertThat(LlmTelemetryService.p95(calls)).isEqualTo(1900);
        assertThat(LlmTelemetryService.p95(List.of())).isZero();
    }

    private static double round(double v) {
        return Math.round(v * 1000) / 1000.0;
    }
}
