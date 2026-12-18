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
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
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

    /**
     * Resolved connection settings; endpoint is null when export is off, with the reason why.
     * misconfigured = values were given but are unusable (logged as a warning, not as info).
     * warning = tracing is on, but something looks wrong (e.g. the two keys swapped).
     */
    record Settings(String endpoint, String authorization, String disabledReason, boolean misconfigured,
                    String warning) {
        static Settings off(String reason, boolean misconfigured) {
            return new Settings(null, null, reason, misconfigured, null);
        }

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
                if (settings.warning() != null) {
                    log.warn("Langfuse: {}", settings.warning());
                }
            } catch (RuntimeException e) {
                log.warn("Langfuse tracing disabled: exporter could not start ({}: {})", e.getClass().getSimpleName(),
                        SecretScrubber.sanitizeReason(e.getMessage(), 200));
                p = null;
            }
        } else if (settings.disabledReason() != null) {
            if (settings.misconfigured()) {
                log.warn("Langfuse tracing disabled: {}", settings.disabledReason());
            } else {
                log.info("Langfuse tracing disabled: {}", settings.disabledReason());
            }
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
            return Settings.off(null, false);
        }
        Boolean flag = p.enabledFlag();
        if (Boolean.FALSE.equals(flag)) {
            return Settings.off("LANGFUSE_ENABLED=false", false);
        }
        String url = clean(p.baseUrl());
        String publicKey = clean(p.publicKey());
        String secretKey = clean(p.secretKey());
        boolean hasUrl = notBlank(url);
        boolean hasKeys = notBlank(publicKey) && notBlank(secretKey);
        if (!hasUrl || !hasKeys) {
            // Not configured at all: stay quiet unless tracing was explicitly requested or a key was given.
            List<String> missing = new ArrayList<>();
            if (!hasUrl) missing.add("LANGFUSE_BASE_URL");
            if (!notBlank(publicKey)) missing.add("LANGFUSE_PUBLIC_KEY");
            if (!notBlank(secretKey)) missing.add("LANGFUSE_SECRET_KEY");
            boolean attempted = Boolean.TRUE.equals(flag) || notBlank(publicKey) || notBlank(secretKey);
            return Settings.off(attempted ? String.join(", ", missing) + " not set" : null, attempted);
        }
        String problem = urlProblem(url);
        if (problem != null) {
            return Settings.off("LANGFUSE_BASE_URL is not a valid URL (" + problem
                    + "); expected e.g. https://jp.cloud.langfuse.com", true);
        }
        String base = baseUrl(url);
        try {
            URI uri = URI.create(base);
            if (uri.getHost() == null || !("https".equalsIgnoreCase(uri.getScheme()) || "http".equalsIgnoreCase(uri.getScheme()))) {
                return Settings.off("LANGFUSE_BASE_URL is not an http(s) URL; expected e.g. https://jp.cloud.langfuse.com",
                        true);
            }
        } catch (IllegalArgumentException e) {
            return Settings.off("LANGFUSE_BASE_URL is not a valid URL; expected e.g. https://jp.cloud.langfuse.com", true);
        }
        String warning = null;
        if (publicKey.startsWith("sk-lf-") && secretKey.startsWith("pk-lf-")) {
            warning = "LANGFUSE_PUBLIC_KEY and LANGFUSE_SECRET_KEY look swapped (public keys start with pk-lf-, "
                    + "secret keys with sk-lf-); Langfuse will reject the spans with HTTP 401";
        }
        String credentials = publicKey + ":" + secretKey;
        String auth = "Basic " + Base64.getEncoder().encodeToString(credentials.getBytes(StandardCharsets.UTF_8));
        return new Settings(base + TRACES_PATH, auth, null, false, warning);
    }

    /**
     * Removes what copy-pasting and shell quoting leave around a value: surrounding whitespace
     * (including non-breaking spaces), byte-order marks and zero-width characters, and wrapping
     * quotes, e.g. {@code $env:LANGFUSE_BASE_URL = '"https://jp.cloud.langfuse.com"'} or a line
     * copied from a .env file.
     */
    static String clean(String value) {
        if (value == null) {
            return null;
        }
        String v = value.replaceAll("[\\uFEFF\\u200B\\u200C\\u200D\\u2060]", "").replace(' ', ' ').strip();
        while (v.length() >= 1 && (v.charAt(0) == '"' || v.charAt(0) == '\'')) {
            v = v.substring(1).strip();
        }
        while (v.length() >= 1 && (v.charAt(v.length() - 1) == '"' || v.charAt(v.length() - 1) == '\'')) {
            v = v.substring(0, v.length() - 1).strip();
        }
        return v;
    }

    /**
     * Base URL without the OTLP path: accepts the Langfuse host with or without a scheme
     * (https is assumed), a trailing slash, and the /api/public/otel or full traces endpoint.
     */
    static String baseUrl(String cleaned) {
        String base = cleaned.contains("://") ? cleaned : "https://" + cleaned;
        base = base.replaceAll("/+$", "");
        for (String suffix : List.of(TRACES_PATH, "/api/public/otel/v1", "/api/public/otel")) {
            if (base.endsWith(suffix)) {
                base = base.substring(0, base.length() - suffix.length()).replaceAll("/+$", "");
                break;
            }
        }
        return base;
    }

    /** Names the first character no URL may contain, without echoing the value itself. */
    static String urlProblem(String cleaned) {
        for (int i = 0; i < cleaned.length(); i++) {
            char c = cleaned.charAt(i);
            String what = Character.isWhitespace(c) ? "a space"
                    : c < 0x20 || c == 0x7F ? "a control character"
                    : c > 0x7E ? "a non-ASCII character (U+" + String.format("%04X", (int) c) + ")"
                    : "\"'<>{}|\\^`".indexOf(c) >= 0 ? "the character " + c
                    : null;
            if (what != null) {
                return "contains " + what + " at position " + (i + 1);
            }
        }
        return null;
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
