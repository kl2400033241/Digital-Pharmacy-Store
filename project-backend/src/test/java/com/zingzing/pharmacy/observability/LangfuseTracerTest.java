package com.zingzing.pharmacy.observability;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zingzing.pharmacy.config.AppProperties;
import com.zingzing.pharmacy.config.LangfuseProperties;
import com.zingzing.pharmacy.dto.ObservabilityDtos.LlmCallDto;
import com.zingzing.pharmacy.model.LlmCallLog;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.common.AttributeType;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter;
import io.opentelemetry.sdk.trace.data.SpanData;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

class LangfuseTracerTest {

    private final InMemorySpanExporter exporter = InMemorySpanExporter.create();
    private final LangfuseTracer tracer = new LangfuseTracer(exporter);

    @AfterEach
    void tearDown() {
        tracer.shutdown();
        MDC.clear();
    }

    private static LlmCallDto call(String model, LlmStatus status, String reason, int in, int out, int total) {
        return new LlmCallDto("call-1", Instant.parse("2026-12-17T10:00:01Z"), "req-abc-123", model,
                LlmTask.PRESCRIPTION_SCAN, 1500, status, 3, 2, reason, null, in, out, total, null);
    }

    @Test
    void mapsGenAiAndPharmacyAttributesWithIntegerTokenCounts() {
        String traceId = tracer.export(call("gemini-3.5-flash-lite", LlmStatus.SUCCESS, "2 line(s) need manual review",
                1290, 215, 1505));

        assertThat(traceId).matches("[0-9a-f]{32}");
        SpanData span = exporter.getFinishedSpanItems().get(0);
        assertThat(span.getTraceId()).isEqualTo(traceId);
        assertThat(span.getName()).isEqualTo("llm.prescription_scan");
        assertThat(span.getKind()).isEqualTo(SpanKind.CLIENT);
        assertThat(span.getStatus().getStatusCode()).isEqualTo(StatusCode.OK);
        assertThat(TimeUnit.NANOSECONDS.toMillis(span.getEndEpochNanos() - span.getStartEpochNanos())).isEqualTo(1500);
        assertThat(span.getResource().getAttribute(AttributeKey.stringKey("service.name"))).isEqualTo("zing-zing-pharmacy");

        var a = span.getAttributes();
        assertThat(a.get(AttributeKey.stringKey("gen_ai.request.model"))).isEqualTo("gemini-3.5-flash-lite");
        assertThat(a.get(AttributeKey.stringKey("gen_ai.response.model"))).isEqualTo("gemini-3.5-flash-lite");
        assertThat(a.get(AttributeKey.longKey("gen_ai.usage.input_tokens"))).isEqualTo(1290L);
        assertThat(a.get(AttributeKey.longKey("gen_ai.usage.output_tokens"))).isEqualTo(215L);
        assertThat(a.get(AttributeKey.longKey("gen_ai.usage.total_tokens"))).isEqualTo(1505L);
        assertThat(a.get(AttributeKey.stringKey("langfuse.observation.type"))).isEqualTo("generation");
        assertThat(a.get(AttributeKey.stringKey("pharmacy.llm.task"))).isEqualTo("prescription_scan");
        assertThat(a.get(AttributeKey.stringKey("pharmacy.llm.status"))).isEqualTo("SUCCESS");
        assertThat(a.get(AttributeKey.longKey("pharmacy.llm.latency_ms"))).isEqualTo(1500L);
        assertThat(a.get(AttributeKey.longKey("pharmacy.llm.matched_count"))).isEqualTo(3L);
        assertThat(a.get(AttributeKey.longKey("pharmacy.llm.unresolved_count"))).isEqualTo(2L);
        assertThat(a.get(AttributeKey.stringKey("pharmacy.llm.reason"))).isEqualTo("2 line(s) need manual review");
        assertThat(a.get(AttributeKey.stringKey("pharmacy.request_id"))).isEqualTo("req-abc-123");

        // Token counts are OTLP integers, not strings or doubles.
        a.forEach((key, value) -> {
            if (key.getKey().startsWith("gen_ai.usage.")) {
                assertThat(key.getType()).isEqualTo(AttributeType.LONG);
            }
        });
    }

    @Test
    void failuresAreErrorSpansWithZeroTokensAndScrubbedReason() {
        String key = "AI" + "zaSyA1234567890abcdefghijklmnopqrstu";
        tracer.export(call("gemini-3.8-flash", LlmStatus.AUTH_ERROR,
                "x-goog-api-key: " + key + " token=abc123secret for jane@example.com", 0, 0, 0));

        SpanData span = exporter.getFinishedSpanItems().get(0);
        assertThat(span.getStatus().getStatusCode()).isEqualTo(StatusCode.ERROR);
        var a = span.getAttributes();
        assertThat(a.get(AttributeKey.longKey("gen_ai.usage.input_tokens"))).isZero();
        assertThat(a.get(AttributeKey.longKey("gen_ai.usage.output_tokens"))).isZero();
        String exported = a.asMap().toString();
        assertThat(exported).doesNotContain("zaSyA1234567890").doesNotContain("abc123secret")
                .doesNotContain("jane@example.com");
    }

    @Test
    void builtInFallbackIsASpanNotAGeneration() {
        tracer.export(call(LlmTelemetryService.BUILT_IN, LlmStatus.FALLBACK, "Fallback Mode after RATE_LIMIT", 0, 0, 0));
        var a = exporter.getFinishedSpanItems().get(0).getAttributes();
        assertThat(a.get(AttributeKey.stringKey("langfuse.observation.type"))).isEqualTo("span");
        assertThat(a.get(AttributeKey.stringKey("gen_ai.system"))).isEqualTo("built-in");
    }

    @Test
    void telemetryRecordsTheTraceIdAndPersistsIt() {
        AppProperties props = new AppProperties(null, null, null, null, null,
                new AppProperties.Alerts("", 300, 10, 0.3, 3, 5000));
        SimpleMeterRegistry meters = new SimpleMeterRegistry();
        LlmTelemetryService telemetry = new LlmTelemetryService(meters, new AlertService(props, meters, new ObjectMapper()),
                new ObjectMapper().findAndRegisterModules(), null, tracer);
        MDC.put(LlmTelemetryService.MDC_REQUEST_ID, "req-trace-1");
        LlmCallDto recorded = telemetry.record("gemini-3.5-flash-lite", LlmTask.SEARCH, 300, LlmStatus.SUCCESS, 1, 0,
                null, new TokenUsage(40, 12, 52));

        SpanData span = exporter.getFinishedSpanItems().get(0);
        assertThat(recorded.langfuseTraceId()).isEqualTo(span.getTraceId());
        assertThat(span.getAttributes().get(AttributeKey.stringKey("pharmacy.request_id"))).isEqualTo("req-trace-1");
        assertThat(span.getAttributes().get(AttributeKey.stringKey("pharmacy.llm.call_id"))).isEqualTo(recorded.id());
        LlmCallLog row = LlmCallLogStore.toEntity(recorded);
        assertThat(row.getLangfuseTraceId()).isEqualTo(span.getTraceId());
        assertThat(row.getTotalTokens()).isEqualTo(52);
    }

    // ---------- configuration ----------

    @Test
    void disabledWhenEnvVarsAreMissingOrExplicitlyOff() {
        assertThat(LangfuseTracer.resolve(new LangfuseProperties(null, null, null, null)).enabled()).isFalse();
        assertThat(LangfuseTracer.resolve(new LangfuseProperties("", "", "", "")).enabled()).isFalse();
        assertThat(LangfuseTracer.resolve(new LangfuseProperties(null, "https://cloud.langfuse.com", "pk-lf-1", null))
                .enabled()).isFalse();
        assertThat(LangfuseTracer.resolve(new LangfuseProperties("true", null, "pk-lf-1", "sk-lf-1")).disabledReason())
                .contains("LANGFUSE_BASE_URL");
        assertThat(LangfuseTracer.resolve(new LangfuseProperties("false", "https://cloud.langfuse.com", "pk-lf-1",
                "sk-lf-1")).enabled()).isFalse();
        assertThat(LangfuseTracer.resolve(new LangfuseProperties(null, "ftp://example.org", "pk-lf-1", "sk-lf-1"))
                .enabled()).isFalse();
        assertThat(LangfuseTracer.resolve(new LangfuseProperties(null, "not a url", "pk-lf-1", "sk-lf-1"))
                .enabled()).isFalse();

        // Building the bean with nothing configured: no exception, no exporter, export is a no-op.
        assertThatCode(() -> {
            LangfuseTracer off = new LangfuseTracer(new LangfuseProperties(null, null, null, null));
            assertThat(off.enabled()).isFalse();
            assertThat(off.endpoint()).isNull();
            assertThat(off.export(call("m", LlmStatus.SUCCESS, null, 1, 1, 2))).isNull();
            assertThat(off.flush(java.time.Duration.ofSeconds(1))).isTrue();
            off.shutdown();
        }).doesNotThrowAnyException();
        assertThat(LangfuseTracer.disabled().enabled()).isFalse();
    }

    @Test
    void enabledSettingsTargetTheOtlpTracesEndpointWithBasicAuth() {
        var s = LangfuseTracer.resolve(new LangfuseProperties(null, "https://cloud.langfuse.com/", " pk-lf-123 ",
                "sk-lf-456"));
        assertThat(s.enabled()).isTrue();
        assertThat(s.endpoint()).isEqualTo("https://cloud.langfuse.com/api/public/otel/v1/traces");
        assertThat(s.authorization()).isEqualTo("Basic "
                + Base64.getEncoder().encodeToString("pk-lf-123:sk-lf-456".getBytes(StandardCharsets.UTF_8)));
        assertThat(s.toString()).doesNotContain("sk-lf-456").doesNotContain(s.authorization());

        // A full endpoint is accepted too, and LANGFUSE_ENABLED=true with credentials keeps it on.
        assertThat(LangfuseTracer.resolve(new LangfuseProperties("true",
                "http://localhost:3000/api/public/otel/v1/traces", "pk", "sk")).endpoint())
                .isEqualTo("http://localhost:3000/api/public/otel/v1/traces");
        assertThat(new LangfuseProperties(null, "u", "pk-lf-123", "sk-lf-456").toString())
                .doesNotContain("sk-lf-456").doesNotContain("pk-lf-123");
    }

    @Test
    void anEnabledTracerStartsWithoutContactingLangfuse() {
        // The exporter only connects when a batch is sent, so startup never fails on network problems.
        LangfuseTracer live = new LangfuseTracer(new LangfuseProperties(null, "http://127.0.0.1:9", "pk-lf-1", "sk-lf-1"));
        try {
            assertThat(live.enabled()).isTrue();
            assertThat(live.endpoint()).isEqualTo("http://127.0.0.1:9/api/public/otel/v1/traces");
            assertThat(live.export(call("gemini-3.5-flash-lite", LlmStatus.SUCCESS, null, 1, 1, 2))).matches("[0-9a-f]{32}");
        } finally {
            live.shutdown();
        }
    }
}
