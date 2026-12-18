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

import com.sun.net.httpserver.HttpServer;

import java.io.ByteArrayInputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.zip.GZIPInputStream;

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
    void quotedOrPastedEnvValuesStillResolveToTheLangfuseEndpoint() {
        String expected = "https://jp.cloud.langfuse.com/api/public/otel/v1/traces";
        for (String url : List.of(
                "\"https://jp.cloud.langfuse.com\"",                 // $env:X = '"https://..."'
                "'https://jp.cloud.langfuse.com/'",
                "﻿https://jp.cloud.langfuse.com ",          // BOM + non-breaking space from a copy
                " https://jp.cloud.langfuse.com​ ",
                "jp.cloud.langfuse.com",                             // no scheme: https assumed
                "https://jp.cloud.langfuse.com/api/public/otel",
                "https://jp.cloud.langfuse.com/api/public/otel/v1/traces/")) {
            var s = LangfuseTracer.resolve(new LangfuseProperties(null, url, "pk-lf-123", "sk-lf-456"));
            assertThat(s.enabled()).as(url).isTrue();
            assertThat(s.endpoint()).as(url).isEqualTo(expected);
        }
        // Quoted keys would otherwise be sent inside the Basic credentials and rejected with HTTP 401.
        var s = LangfuseTracer.resolve(new LangfuseProperties(" \"true\" ", "https://jp.cloud.langfuse.com",
                "\"pk-lf-123\"", "'sk-lf-456' "));
        assertThat(s.authorization()).isEqualTo("Basic "
                + Base64.getEncoder().encodeToString("pk-lf-123:sk-lf-456".getBytes(StandardCharsets.UTF_8)));
        assertThat(s.warning()).isNull();
    }

    @Test
    void unusableValuesAreReportedPreciselyWithoutEchoingThem() {
        var s = LangfuseTracer.resolve(new LangfuseProperties(null, "https://my langfuse.example", "pk-lf-1", "sk-lf-1"));
        assertThat(s.enabled()).isFalse();
        assertThat(s.misconfigured()).isTrue();
        assertThat(s.disabledReason()).contains("a space at position 11").doesNotContain("my langfuse");

        var missing = LangfuseTracer.resolve(new LangfuseProperties(null, "https://jp.cloud.langfuse.com", "pk-lf-1", " "));
        assertThat(missing.disabledReason()).isEqualTo("LANGFUSE_SECRET_KEY not set");
        assertThat(missing.misconfigured()).isTrue();

        // Only the base URL from .env.example, no keys: tracing simply off, nothing to warn about.
        var untouched = LangfuseTracer.resolve(new LangfuseProperties(null, "https://cloud.langfuse.com", null, null));
        assertThat(untouched.enabled()).isFalse();
        assertThat(untouched.disabledReason()).isNull();

        var swapped = LangfuseTracer.resolve(new LangfuseProperties(null, "https://jp.cloud.langfuse.com", "sk-lf-1", "pk-lf-1"));
        assertThat(swapped.enabled()).isTrue();
        assertThat(swapped.warning()).contains("swapped").doesNotContain("sk-lf-1");
    }

    @Test
    void exportsOtlpOverHttpWithBasicAuthAndStoresTheSameTraceId() throws Exception {
        List<String> paths = new CopyOnWriteArrayList<>();
        List<String> auths = new CopyOnWriteArrayList<>();
        List<String> types = new CopyOnWriteArrayList<>();
        List<byte[]> bodies = new CopyOnWriteArrayList<>();
        HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", exchange -> {
            paths.add(exchange.getRequestURI().getPath());
            auths.add(exchange.getRequestHeaders().getFirst("Authorization"));
            types.add(exchange.getRequestHeaders().getFirst("Content-Type"));
            byte[] body = exchange.getRequestBody().readAllBytes();
            if ("gzip".equalsIgnoreCase(exchange.getRequestHeaders().getFirst("Content-Encoding"))) {
                body = new GZIPInputStream(new ByteArrayInputStream(body)).readAllBytes();
            }
            bodies.add(body);
            exchange.getResponseHeaders().add("Content-Type", "application/x-protobuf");
            exchange.sendResponseHeaders(200, -1);   // empty ExportTraceServiceResponse
            exchange.close();
        });
        server.start();
        // Quoted URL and keys, as they arrive from a careless $env: assignment: must still export.
        LangfuseTracer live = new LangfuseTracer(new LangfuseProperties(null,
                "\"http://127.0.0.1:" + server.getAddress().getPort() + "/\"", "\"pk-lf-test\"", "\"sk-lf-test\""));
        try {
            AppProperties props = new AppProperties(null, null, null, null, null,
                    new AppProperties.Alerts("", 300, 10, 0.3, 3, 5000));
            SimpleMeterRegistry meters = new SimpleMeterRegistry();
            LlmTelemetryService telemetry = new LlmTelemetryService(meters,
                    new AlertService(props, meters, new ObjectMapper()), new ObjectMapper().findAndRegisterModules(), null, live);

            LlmCallDto recorded = telemetry.record("gemini-3.1-flash-lite", LlmTask.PRESCRIPTION_SCAN, 5968,
                    LlmStatus.SUCCESS, 5, 0, null, new TokenUsage(1278, 430, 1708));
            assertThat(live.flush(Duration.ofSeconds(10))).isTrue();

            assertThat(recorded.langfuseTraceId()).matches("[0-9a-f]{32}");
            assertThat(paths).containsExactly(LangfuseTracer.TRACES_PATH);
            assertThat(auths).containsExactly("Basic "
                    + Base64.getEncoder().encodeToString("pk-lf-test:sk-lf-test".getBytes(StandardCharsets.UTF_8)));
            assertThat(types).containsExactly("application/x-protobuf");

            // The OTLP payload carries the very trace id that is stored in llm_call_logs.langfuse_trace_id.
            byte[] body = bodies.get(0);
            assertThat(indexOf(body, HexFormat.of().parseHex(recorded.langfuseTraceId()))).isNotNegative();
            String text = new String(body, StandardCharsets.ISO_8859_1);
            assertThat(text).contains("gen_ai.usage.input_tokens").contains("gen_ai.usage.total_tokens")
                    .contains("gemini-3.1-flash-lite").contains("llm.prescription_scan")
                    .doesNotContain("sk-lf-test");
            assertThat(LlmCallLogStore.toEntity(recorded).getLangfuseTraceId()).isEqualTo(recorded.langfuseTraceId());
        } finally {
            live.shutdown();
            server.stop(0);
        }
    }

    private static int indexOf(byte[] haystack, byte[] needle) {
        outer:
        for (int i = 0; i <= haystack.length - needle.length; i++) {
            for (int j = 0; j < needle.length; j++) {
                if (haystack[i + j] != needle[j]) {
                    continue outer;
                }
            }
            return i;
        }
        return -1;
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
