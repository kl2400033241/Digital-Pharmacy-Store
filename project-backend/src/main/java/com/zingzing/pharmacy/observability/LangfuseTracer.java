package com.zingzing.pharmacy.observability;

import com.zingzing.pharmacy.config.LangfuseProperties;
import com.zingzing.pharmacy.dto.ObservabilityDtos.LlmCallDto;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.common.AttributesBuilder;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.api.trace.Tracer;
import io.opentelemetry.exporter.otlp.http.trace.OtlpHttpSpanExporter;
import io.opentelemetry.sdk.resources.Resource;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.SpanProcessor;
import io.opentelemetry.sdk.trace.export.BatchSpanProcessor;
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor;
import io.opentelemetry.sdk.trace.export.SpanExporter;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.concurrent.TimeUnit;

/**
 * Optional export of each recorded LLM call as one OpenTelemetry span to Langfuse's
 * OTLP endpoint ({@code <LANGFUSE_BASE_URL>/api/public/otel/v1/traces}), authenticated
 * with HTTP Basic (public key : secret key). Spans are batched and sent in the
 * background; export problems never reach the request. When Langfuse is not
 * configured no OpenTelemetry objects are created and {@link #export} returns null.
 * <p>
 * Attributes follow the GenAI semantic conventions Langfuse maps to generations:
 * {@code gen_ai.request.model}, {@code gen_ai.response.model}, and integer
 * {@code gen_ai.usage.input_tokens} / {@code gen_ai.usage.output_tokens}; plus the
 * pharmacy task, status, latency, matched / unresolved counts, the sanitized reason and
 * the X-Request-ID. Nothing else about the request (prompt, user, key) is exported.
 */
@Component
public class LangfuseTracer {

    public static final String TRACES_PATH = "/api/public/otel/v1/traces";
    static final String SERVICE_NAME = "zing-zing-pharmacy";
    private static final Logger log = LoggerFactory.getLogger(LangfuseTracer.class);

    static final AttributeKey<String> REQUEST_MODEL = AttributeKey.stringKey("gen_ai.request.model");
    static final AttributeKey<String> RESPONSE_MODEL = AttributeKey.stringKey("gen_ai.response.model");
    static final AttributeKey<String> SYSTEM = AttributeKey.stringKey("gen_ai.system");
    static final AttributeKey<String> OPERATION = AttributeKey.stringKey("gen_ai.operation.name");
    static final AttributeKey<Long> INPUT_TOKENS = AttributeKey.longKey("gen_ai.usage.input_tokens");
    static final AttributeKey<Long> OUTPUT_TOKENS = AttributeKey.longKey("gen_ai.usage.output_tokens");
    static final AttributeKey<Long> TOTAL_TOKENS = AttributeKey.longKey("gen_ai.usage.total_tokens");
    static final AttributeKey<String> OBSERVATION_TYPE = AttributeKey.stringKey("langfuse.observation.type");
    static final AttributeKey<String> TRACE_NAME = AttributeKey.stringKey("langfuse.trace.name");
    static final AttributeKey<String> TASK = AttributeKey.stringKey("pharmacy.llm.task");
    static final AttributeKey<String> STATUS = AttributeKey.stringKey("pharmacy.llm.status");
    static final AttributeKey<Long> LATENCY_MS = AttributeKey.longKey("pharmacy.llm.latency_ms");
    static final AttributeKey<Long> MATCHED = AttributeKey.longKey("pharmacy.llm.matched_count");
    static final AttributeKey<Long> UNRESOLVED = AttributeKey.longKey("pharmacy.llm.unresolved_count");
    static final AttributeKey<String> REASON = AttributeKey.stringKey("pharmacy.llm.reason");
    static final AttributeKey<String> CALL_ID = AttributeKey.stringKey("pharmacy.llm.call_id");
    static final AttributeKey<String> REQUEST_ID = AttributeKey.stringKey("pharmacy.request_id");

    /** Resolved connection settings; endpoint is null when export is off, with the reason why. */
    record Settings(String endpoint, String authorization, String disabledReason) {
        boolean enabled() {
            return endpoint != null;
        }

        @Override
        public String toString() {
            return "Settings[endpoint=" + endpoint + ", disabledReason=" + disabledReason + "]";
        }
    }

    private final SdkTracerProvider provider;
    private final Tracer tracer;
    private final String endpoint;

    @Autowired
    public LangfuseTracer(LangfuseProperties properties) {
        Settings settings = resolve(properties);
        SdkTracerProvider p = null;
        if (settings.enabled()) {
            try {
                SpanExporter exporter = OtlpHttpSpanExporter.builder()
                        .setEndpoint(settings.endpoint())
                        .addHeader("Authorization", settings.authorization())
                        .setTimeout(Duration.ofSeconds(10))
                        .build();
                p = provider(BatchSpanProcessor.builder(exporter).build());
                log.info("Langfuse tracing enabled: exporting LLM calls to {}", settings.endpoint());
            } catch (RuntimeException e) {
                log.warn("Langfuse tracing disabled: exporter could not start ({})", e.getClass().getSimpleName());
                p = null;
            }
        } else if (settings.disabledReason() != null) {
            log.info("Langfuse tracing disabled: {}", settings.disabledReason());
        }
        this.provider = p;
        this.tracer = p == null ? null : p.get("com.zingzing.pharmacy.llm");
        this.endpoint = p == null ? null : settings.endpoint();
    }

    /** Tests: export synchronously to the given exporter. */
    LangfuseTracer(SpanExporter exporter) {
        this.provider = provider(SimpleSpanProcessor.create(exporter));
        this.tracer = provider.get("com.zingzing.pharmacy.llm");
        this.endpoint = "test";
    }

    public static LangfuseTracer disabled() {
        return new LangfuseTracer(new LangfuseProperties("false", null, null, null));
    }

    private static SdkTracerProvider provider(SpanProcessor processor) {
        return SdkTracerProvider.builder()
                .setResource(Resource.getDefault().merge(Resource.create(
                        Attributes.of(AttributeKey.stringKey("service.name"), SERVICE_NAME))))
                .addSpanProcessor(processor)
                .build();
    }

    static Settings resolve(LangfuseProperties p) {
        if (p == null) {
            return new Settings(null, null, null);
        }
        Boolean flag = p.enabledFlag();
        if (Boolean.FALSE.equals(flag)) {
            return new Settings(null, null, "LANGFUSE_ENABLED=false");
        }
        boolean hasUrl = notBlank(p.baseUrl());
        boolean hasKeys = notBlank(p.publicKey()) && notBlank(p.secretKey());
        if (!hasUrl || !hasKeys) {
            // Not configured at all: stay quiet unless tracing was explicitly requested.
            String missing = !hasUrl ? "LANGFUSE_BASE_URL" : "LANGFUSE_PUBLIC_KEY / LANGFUSE_SECRET_KEY";
            return new Settings(null, null, Boolean.TRUE.equals(flag) ? missing + " not set" : null);
        }
        String base = p.baseUrl().trim().replaceAll("/+$", "");
        if (base.endsWith(TRACES_PATH)) {
            base = base.substring(0, base.length() - TRACES_PATH.length());
        }
        try {
            URI uri = URI.create(base);
            if (uri.getHost() == null || !("https".equalsIgnoreCase(uri.getScheme()) || "http".equalsIgnoreCase(uri.getScheme()))) {
                return new Settings(null, null, "LANGFUSE_BASE_URL is not an http(s) URL");
            }
        } catch (IllegalArgumentException e) {
            return new Settings(null, null, "LANGFUSE_BASE_URL is not a valid URL");
        }
        String credentials = p.publicKey().trim() + ":" + p.secretKey().trim();
        String auth = "Basic " + Base64.getEncoder().encodeToString(credentials.getBytes(StandardCharsets.UTF_8));
        return new Settings(base + TRACES_PATH, auth, null);
    }

    private static boolean notBlank(String s) {
        return s != null && !s.isBlank();
    }

    public boolean enabled() {
        return tracer != null;
    }

    /** Traces endpoint in use, or null when disabled. */
    public String endpoint() {
        return endpoint;
    }

    /**
     * Emits one span for the call and returns its 32-hex-character trace id, or null when
     * tracing is off or the span could not be created. Never throws.
     */
    public String export(LlmCallDto call) {
        if (tracer == null || call == null) {
            return null;
        }
        try {
            Instant end = call.timestamp() == null ? Instant.now() : call.timestamp();
            Instant start = end.minusMillis(Math.max(0, call.latencyMs()));
            Span span = tracer.spanBuilder("llm." + call.task().id())
                    .setSpanKind(SpanKind.CLIENT)
                    .setNoParent()
                    .setStartTimestamp(start)
                    .setAllAttributes(attributes(call))
                    .startSpan();
            if (call.status().isProviderFailure()) {
                span.setStatus(StatusCode.ERROR, call.status().name());
            } else {
                span.setStatus(StatusCode.OK);
            }
            span.end(end);
            String traceId = span.getSpanContext().getTraceId();
            return span.getSpanContext().isValid() ? traceId : null;
        } catch (RuntimeException e) {
            log.warn("Langfuse span not created: {}", e.getClass().getSimpleName());
            return null;
        }
    }

    /** OTLP attributes for one call. Reason and request id are scrubbed again here. */
    static Attributes attributes(LlmCallDto call) {
        boolean builtIn = call.model() == null || LlmTelemetryService.BUILT_IN.equals(call.model());
        String model = builtIn ? LlmTelemetryService.BUILT_IN : call.model();
        AttributesBuilder a = Attributes.builder()
                .put(SYSTEM, builtIn ? "built-in" : "gemini")
                .put(OPERATION, call.task() == LlmTask.PRESCRIPTION_SCAN ? "generate_content" : "chat")
                .put(REQUEST_MODEL, model)
                .put(RESPONSE_MODEL, model)
                .put(INPUT_TOKENS, (long) Math.max(0, call.inputTokens()))
                .put(OUTPUT_TOKENS, (long) Math.max(0, call.outputTokens()))
                .put(TOTAL_TOKENS, (long) Math.max(0, call.totalTokens()))
                .put(OBSERVATION_TYPE, builtIn ? "span" : "generation")
                .put(TRACE_NAME, "pharmacy." + call.task().id())
                .put(TASK, call.task().id())
                .put(STATUS, call.status().name())
                .put(LATENCY_MS, Math.max(0, call.latencyMs()))
                .put(MATCHED, (long) Math.max(0, call.matchedItems()))
                .put(UNRESOLVED, (long) Math.max(0, call.unresolvedItems()))
                .put(CALL_ID, call.id());
        String reason = SecretScrubber.sanitizeReason(call.reason(), 240);
        if (reason != null) {
            a.put(REASON, reason);
        }
        String requestId = SecretScrubber.scrub(call.requestId());
        if (requestId != null && !requestId.isBlank()) {
            a.put(REQUEST_ID, requestId);
        }
        return a.build();
    }

    /** Sends queued spans (tests, shutdown). */
    public boolean flush(Duration timeout) {
        return provider == null || provider.forceFlush().join(timeout.toMillis(), TimeUnit.MILLISECONDS).isSuccess();
    }

    @PreDestroy
    void shutdown() {
        if (provider != null) {
            provider.shutdown().join(5, TimeUnit.SECONDS);
        }
    }
}
