package com.zingzing.pharmacy.service.assistant;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.zingzing.pharmacy.config.AppProperties;
import com.zingzing.pharmacy.observability.TokenUsage;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Minimal client for the Generative Language API {@code generateContent} call
 * with function calling. The key travels in the {@code x-goog-api-key} header,
 * never in the URL, so it cannot leak into access logs.
 */
@Component
public class GeminiClient {

    /** Free-tier models in fallback order. */
    public static final List<String> MODELS = List.of("gemini-3.5-flash-lite", "gemini-3.1-flash-lite", "gemini-3.8-flash");
    public static final Map<String, String> LABELS = Map.of(
            "gemini-3.5-flash-lite", "Gemini 3.5 Flash-Lite",
            "gemini-3.1-flash-lite", "Gemini 3.1 Flash-Lite",
            "gemini-3.8-flash", "Gemini 3.8 Flash");

    private static final Pattern MODEL_ID = Pattern.compile("^[a-z0-9][a-z0-9.-]{2,63}$");
    private static final Pattern RETRY_DELAY = Pattern.compile("^(\\d+(?:\\.\\d+)?)s$");

    /**
     * Google AI Studio key formats. Both are API keys and are sent the same way, in the
     * {@code x-goog-api-key} header: legacy standard keys ("AIza" + 35 characters) and the
     * auth keys AI Studio issues since May 2026 ("AQ." prefix, about 53 characters in total).
     */
    private static final Pattern LEGACY_KEY = Pattern.compile("^AIza[0-9A-Za-z_\\-]{35}$");
    private static final Pattern AUTH_KEY = Pattern.compile("^AQ\\.[0-9A-Za-z_\\-]{20,200}$");

    public static boolean isValidApiKey(String key) {
        return key != null && (LEGACY_KEY.matcher(key).matches() || AUTH_KEY.matcher(key).matches());
    }

    /** Non-secret display form: the format prefix and the last four characters. */
    public static String keyHint(String key) {
        if (key == null || key.length() < 12) {
            return null;
        }
        String prefix = key.startsWith("AQ.") ? "AQ." : key.startsWith("AIza") ? "AIza" : "";
        return prefix + "••••" + key.substring(key.length() - 4);
    }

    public record FunctionCall(String name, JsonNode args) {
    }

    /** A model reply and the tokens it cost (zero when the response had no usageMetadata). */
    public record Result(String text, List<FunctionCall> calls, TokenUsage usage) {
        public Result {
            usage = TokenUsage.orNone(usage);
        }

        public Result(String text, List<FunctionCall> calls) {
            this(text, calls, TokenUsage.NONE);
        }
    }

    /** Structured JSON read from an image, and the tokens the call cost. */
    public record VisionResult(JsonNode json, TokenUsage usage) {
        public VisionResult {
            usage = TokenUsage.orNone(usage);
        }
    }

    /**
     * A failed call. status 0 means a network or timeout problem. reason is Google's
     * machine-readable error reason (e.g. API_KEY_INVALID, ACCESS_TOKEN_TYPE_UNSUPPORTED,
     * SERVICE_DISABLED) when the response carried one.
     */
    public static final String REASON_TIMEOUT = "TIMEOUT";
    public static final String REASON_NETWORK = "NETWORK_ERROR";

    public static class GeminiException extends RuntimeException {
        private final int status;
        private final Duration retryAfter;
        private final String reason;
        private final TokenUsage usage;

        public GeminiException(int status, String message, Duration retryAfter) {
            this(status, message, retryAfter, null);
        }

        public GeminiException(int status, String message, Duration retryAfter, String reason) {
            this(status, message, retryAfter, reason, TokenUsage.NONE);
        }

        /** usage: tokens Google billed before the reply turned out unusable (e.g. malformed JSON). */
        public GeminiException(int status, String message, Duration retryAfter, String reason, TokenUsage usage) {
            super(message);
            this.status = status;
            this.retryAfter = retryAfter;
            this.reason = reason;
            this.usage = TokenUsage.orNone(usage);
        }

        /** Tokens the failed call still consumed; zero for HTTP errors, timeouts and network failures. */
        public TokenUsage usage() { return usage; }

        public int status() { return status; }
        public Duration retryAfter() { return retryAfter; }
        public String reason() { return reason; }
        public boolean retryable() { return status == 429 || status == 0 || status >= 500; }
        /** No answer in time: the request limit, the scan budget, or a 504 from Google. */
        public boolean timedOut() { return REASON_TIMEOUT.equals(reason) || status == 504; }
        public boolean keyRejected() {
            return status == 401 || status == 403
                    || (status == 400 && getMessage() != null && getMessage().toLowerCase().contains("api key"));
        }

        /** Telemetry outcome for this failure. */
        public com.zingzing.pharmacy.observability.LlmStatus telemetryStatus() {
            if (keyRejected()) {
                return com.zingzing.pharmacy.observability.LlmStatus.AUTH_ERROR;
            }
            if (timedOut()) {
                return com.zingzing.pharmacy.observability.LlmStatus.TIMEOUT;
            }
            if (status == 0) {
                return com.zingzing.pharmacy.observability.LlmStatus.NETWORK_ERROR;
            }
            return status == 429 || status == 503 ? com.zingzing.pharmacy.observability.LlmStatus.RATE_LIMITED
                    : com.zingzing.pharmacy.observability.LlmStatus.PARSE_ERROR;
        }
    }

    private final ObjectMapper mapper;
    private final HttpClient http;
    private final String baseUrl;
    private final Duration timeout;
    private final Duration visionTimeout;

    public GeminiClient(ObjectMapper mapper, AppProperties properties) {
        this.mapper = mapper;
        AppProperties.Assistant cfg = properties.assistant();
        String base = cfg == null || cfg.geminiBaseUrl() == null || cfg.geminiBaseUrl().isBlank()
                ? "https://generativelanguage.googleapis.com" : cfg.geminiBaseUrl().trim();
        this.baseUrl = base.replaceAll("/+$", "");
        this.timeout = Duration.ofSeconds(Math.max(5, cfg == null ? 20 : cfg.requestTimeoutSeconds()));
        int vision = cfg == null || cfg.visionTimeoutSeconds() <= 0 ? 60 : cfg.visionTimeoutSeconds();
        this.visionTimeout = Duration.ofSeconds(Math.max(1, vision));
        this.http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
    }

    public static boolean isSupportedModel(String model) {
        return model != null && MODELS.contains(model);
    }

    public static String label(String model) {
        return LABELS.getOrDefault(model, model);
    }

    public Result generate(String apiKey, String model, String systemInstruction, ArrayNode contents,
                           ArrayNode functionDeclarations) {
        if (model == null || !MODEL_ID.matcher(model).matches()) {
            throw new GeminiException(400, "Unsupported model id", null);
        }
        ObjectNode body = mapper.createObjectNode();
        body.putObject("systemInstruction").putArray("parts").addObject().put("text", systemInstruction);
        body.set("contents", contents);
        if (functionDeclarations != null && !functionDeclarations.isEmpty()) {
            body.putArray("tools").addObject().set("functionDeclarations", functionDeclarations);
            body.putObject("toolConfig").putObject("functionCallingConfig").put("mode", "AUTO");
        }
        body.putObject("generationConfig").put("temperature", 0.2).put("maxOutputTokens", 400);
        return toResult(send(apiKey, model, body, timeout));
    }

    /**
     * Multimodal structured extraction: one image (sent inline as base64) plus an
     * instruction, answered as JSON that follows responseSchema. Returns the parsed
     * JSON; a reply that is not valid JSON raises a PARSE_ERROR-style exception (status 422).
     */
    public VisionResult extractFromImage(String apiKey, String model, String instruction, byte[] image, String mimeType,
                                         JsonNode responseSchema) {
        return extractFromImage(apiKey, model, instruction, image, mimeType, responseSchema, visionTimeout);
    }

    /** Per-call limit for image requests (GEMINI_VISION_TIMEOUT_SECONDS). */
    public Duration visionTimeout() {
        return visionTimeout;
    }

    /**
     * As above, waiting at most callTimeout (the scanner passes what is left of its budget
     * when that is less than the vision timeout).
     */
    public VisionResult extractFromImage(String apiKey, String model, String instruction, byte[] image, String mimeType,
                                         JsonNode responseSchema, Duration callTimeout) {
        if (model == null || !MODEL_ID.matcher(model).matches()) {
            throw new GeminiException(400, "Unsupported model id", null);
        }
        ObjectNode body = mapper.createObjectNode();
        ArrayNode parts = body.putArray("contents").addObject().put("role", "user").putArray("parts");
        parts.addObject().putObject("inlineData").put("mimeType", mimeType)
                .put("data", java.util.Base64.getEncoder().encodeToString(image));
        parts.addObject().put("text", instruction);
        body.putObject("generationConfig").put("temperature", 0.1).put("maxOutputTokens", 2048)
                .put("responseMimeType", "application/json").set("responseSchema", responseSchema);
        Duration limit = callTimeout == null || callTimeout.isNegative() || callTimeout.isZero() ? visionTimeout : callTimeout;
        Result result = toResult(send(apiKey, model, body, limit));
        String text = result.text() == null ? "" : result.text().trim();
        if (text.startsWith("```")) {
            text = text.replaceAll("^```[a-zA-Z]*\\s*", "").replaceAll("\\s*```$", "");
        }
        try {
            JsonNode json = mapper.readTree(text);
            if (json == null || !json.isObject()) {
                throw new GeminiException(422, "The model did not return a JSON object", null, "PARSE_ERROR",
                        result.usage());
            }
            return new VisionResult(json, result.usage());
        } catch (IOException e) {
            throw new GeminiException(422, "The model returned malformed JSON", null, "PARSE_ERROR", result.usage());
        }
    }

    private JsonNode send(String apiKey, String model, ObjectNode body, Duration callTimeout) {
        HttpRequest request;
        try {
            request = HttpRequest.newBuilder(URI.create(baseUrl + "/v1beta/models/" + model + ":generateContent"))
                    .timeout(callTimeout)
                    .header("Content-Type", "application/json")
                    .header("x-goog-api-key", apiKey)
                    .POST(HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(body), StandardCharsets.UTF_8))
                    .build();
        } catch (IOException e) {
            throw new GeminiException(400, "Could not encode the request", null);
        }

        HttpResponse<String> response;
        try {
            response = http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (HttpTimeoutException e) {
            throw new GeminiException(0, "Timed out after " + callTimeout.toSeconds() + " s waiting for " + model, null,
                    REASON_TIMEOUT);
        } catch (IOException e) {
            throw new GeminiException(0, "Network error: " + e.getClass().getSimpleName(), null, REASON_NETWORK);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new GeminiException(0, "Interrupted", null);
        }

        JsonNode json = parse(response.body());
        if (response.statusCode() / 100 != 2) {
            String message = json.path("error").path("message").asText("HTTP " + response.statusCode());
            throw new GeminiException(response.statusCode(), message, retryAfter(response, json), reason(json));
        }
        return json;
    }

    private JsonNode parse(String body) {
        try {
            return body == null || body.isBlank() ? mapper.createObjectNode() : mapper.readTree(body);
        } catch (IOException e) {
            return mapper.createObjectNode();
        }
    }

    private static Result toResult(JsonNode json) {
        StringBuilder text = new StringBuilder();
        List<FunctionCall> calls = new ArrayList<>();
        for (JsonNode part : json.path("candidates").path(0).path("content").path("parts")) {
            if (part.hasNonNull("text") && !part.path("thought").asBoolean(false)) {
                text.append(part.get("text").asText());
            }
            JsonNode fc = part.get("functionCall");
            if (fc != null && fc.hasNonNull("name")) {
                calls.add(new FunctionCall(fc.get("name").asText(), fc.path("args")));
            }
        }
        return new Result(text.toString().trim(), calls, TokenUsage.fromGemini(json));
    }

    /** Google's ErrorInfo reason, e.g. API_KEY_INVALID or ACCESS_TOKEN_TYPE_UNSUPPORTED. */
    private static String reason(JsonNode json) {
        for (JsonNode d : json.path("error").path("details")) {
            String reason = d.path("reason").asText("");
            if (!reason.isBlank()) {
                return reason;
            }
        }
        return null;
    }

    private static Duration retryAfter(HttpResponse<String> response, JsonNode json) {
        Duration header = response.headers().firstValue("Retry-After").map(v -> {
            try {
                return Duration.ofSeconds(Long.parseLong(v.trim()));
            } catch (NumberFormatException e) {
                return null;
            }
        }).orElse(null);
        if (header != null) {
            return header;
        }
        for (JsonNode d : json.path("error").path("details")) {
            Matcher m = RETRY_DELAY.matcher(d.path("retryDelay").asText(""));
            if (m.matches()) {
                return Duration.ofMillis((long) (Double.parseDouble(m.group(1)) * 1000));
            }
        }
        return null;
    }
}
