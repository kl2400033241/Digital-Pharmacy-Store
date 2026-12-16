package com.zingzing.pharmacy.observability;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zingzing.pharmacy.config.AppProperties;
import com.zingzing.pharmacy.dto.ObservabilityDtos.AlertDto;
import com.zingzing.pharmacy.dto.ObservabilityDtos.LlmCallDto;
import com.zingzing.pharmacy.dto.ObservabilityDtos.Thresholds;
import com.zingzing.pharmacy.exception.ApiException;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.*;

/**
 * Raises deduplicated alerts from LLM telemetry:
 * <ol>
 *   <li>AUTH_KEY_REJECTED: immediately when the provider rejects the API key (401/403)</li>
 *   <li>FALLBACK_SPIKE: when fallback / 429 outcomes exceed the configured share of the last
 *       N model requests, or after N consecutive provider failures</li>
 *   <li>HIGH_LATENCY: when one call takes longer than the latency threshold</li>
 *   <li>QUALITY: when a prescription scan or order request matches nothing, or a reply gets a thumbs-down</li>
 * </ol>
 * An alert with the same type, model and task is not raised again within the cooldown:
 * its occurrence count grows instead. Alerts are kept in memory for the admin dashboard,
 * counted as {@code pharmacy.alerts.triggered} and optionally POSTed to ALERT_WEBHOOK_URL.
 */
@Service
public class AlertService {

    public enum Type { AUTH_KEY_REJECTED, FALLBACK_SPIKE, HIGH_LATENCY, QUALITY }

    private static final Logger log = LoggerFactory.getLogger("pharmacy.alerts");
    private static final int MAX_ALERTS = 200;

    private static final class Alert {
        final String id = UUID.randomUUID().toString();
        final Type type;
        final String severity;
        final String model;
        final String task;
        final String key;
        final Instant firstSeenAt;
        String message;
        Instant lastSeenAt;
        Instant lastNotifiedAt;
        int occurrences = 1;
        boolean acknowledged;
        String acknowledgedBy;
        Instant acknowledgedAt;

        Alert(Type type, String severity, String model, String task, String key, String message, Instant now) {
            this.type = type;
            this.severity = severity;
            this.model = model;
            this.task = task;
            this.key = key;
            this.message = message;
            this.firstSeenAt = now;
            this.lastSeenAt = now;
            this.lastNotifiedAt = now;
        }

        AlertDto dto() {
            return new AlertDto(id, type.name(), severity, model, task, message, firstSeenAt, lastSeenAt, occurrences,
                    acknowledged, acknowledgedBy, acknowledgedAt);
        }
    }

    private final Deque<Alert> alerts = new ArrayDeque<>();
    private final MeterRegistry meters;
    private final ObjectMapper mapper;
    private final AppProperties.Alerts config;
    private final URI webhook;
    private final HttpClient http;
    private Clock clock = Clock.systemUTC();

    public AlertService(AppProperties properties, MeterRegistry meters, ObjectMapper mapper) {
        this.meters = meters;
        this.mapper = mapper;
        AppProperties.Alerts a = properties.alerts();
        this.config = a != null ? a : new AppProperties.Alerts(null, 300, 10, 0.3, 3, 5000);
        this.webhook = parseWebhook(config.webhookUrl());
        this.http = webhook == null ? null : HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    }

    /** Test hook: a fixed or offset clock to exercise cooldowns. */
    void setClock(Clock clock) {
        this.clock = clock;
    }

    public Thresholds thresholds() {
        return new Thresholds(cooldownSeconds(), window(), rateThreshold(), consecutive(), latencyThreshold(),
                webhook != null);
    }

    // ---------- evaluation ----------

    /** Evaluates one recorded call against every threshold; window is the most recent calls, oldest first. */
    public void onCall(LlmCallDto call, List<LlmCallDto> window) {
        String model = call.model();
        String task = call.task().id();
        if (call.status() == LlmStatus.AUTH_ERROR) {
            raise(Type.AUTH_KEY_REJECTED, "critical", model, null,
                    "The AI provider rejected the API key for " + model + (call.reason() != null ? " (" + call.reason() + ")" : "")
                            + ". The assistant is running in Fallback Mode until the key is fixed.");
        }
        if (!LlmTelemetryService.BUILT_IN.equals(model) && call.latencyMs() > latencyThreshold()) {
            raise(Type.HIGH_LATENCY, "warning", model, null,
                    model + " took " + call.latencyMs() + " ms on " + task + " (threshold " + latencyThreshold() + " ms).");
        }
        boolean qualityTask = call.task() == LlmTask.PRESCRIPTION_SCAN || call.task() == LlmTask.ORDER_PREVIEW;
        // A provider failure (rejected key, 429, bad reply) has its own alerts; it says nothing about match quality.
        if (qualityTask && !call.status().isProviderFailure() && call.matchedItems() == 0
                && (call.unresolvedItems() > 0 || call.task() == LlmTask.PRESCRIPTION_SCAN)) {
            raise(Type.QUALITY, "warning", model, task,
                    (call.task() == LlmTask.PRESCRIPTION_SCAN ? "A prescription scan" : "An order request")
                            + " handled by " + model + " matched 0 catalog items (" + call.unresolvedItems()
                            + " unresolved). Review the input or the catalog matcher.");
        }
        evaluateFallbackSpike(window);
    }

    /** A user's or admin's thumbs-down on a reply. */
    public void onNegativeFeedback(LlmCallDto call, String role, String comment) {
        raise(Type.QUALITY, "warning", call.model(), call.task().id(),
                (role == null ? "A user" : "ADMIN".equals(role) ? "An admin" : "A customer") + " marked a "
                        + call.task().id() + " reply from " + call.model() + " as wrong"
                        + (comment != null && !comment.isBlank() ? ": \"" + comment + "\"" : "."));
    }

    /** Only calls on the model path count: built-in runs without a configured key are expected, not failures. */
    private void evaluateFallbackSpike(List<LlmCallDto> window) {
        List<LlmCallDto> modelPath = window.stream()
                .filter(c -> !LlmTelemetryService.BUILT_IN.equals(c.model()) || c.status() == LlmStatus.FALLBACK)
                .toList();
        if (modelPath.isEmpty()) {
            return;
        }
        int n = window();
        List<LlmCallDto> last = modelPath.subList(Math.max(0, modelPath.size() - n), modelPath.size());
        int streak = 0;
        for (int i = last.size() - 1; i >= 0 && isFailure(last.get(i)); i--) {
            streak++;
        }
        long degraded = last.stream()
                .filter(c -> c.status() == LlmStatus.FALLBACK || c.status() == LlmStatus.RATE_LIMITED).count();
        double share = (double) degraded / last.size();
        if (last.size() >= n && share > rateThreshold()) {
            raise(Type.FALLBACK_SPIKE, "warning", "all", null, String.format(Locale.ROOT,
                    "%d of the last %d model requests fell back or were rate limited (%.0f%%, threshold %.0f%%).",
                    degraded, last.size(), share * 100, rateThreshold() * 100));
        } else if (streak >= consecutive()) {
            raise(Type.FALLBACK_SPIKE, "warning", "all", null,
                    streak + " consecutive model requests failed or fell back (threshold " + consecutive() + ").");
        }
    }

    private static boolean isFailure(LlmCallDto c) {
        return c.status() == LlmStatus.FALLBACK || c.status().isProviderFailure();
    }

    // ---------- raising with dedupe and cooldown ----------

    synchronized AlertDto raise(Type type, String severity, String model, String task, String message) {
        Instant now = clock.instant();
        String key = type + "|" + model + "|" + (task == null ? "" : task);
        Alert existing = alerts.stream().filter(a -> a.key.equals(key)).findFirst().orElse(null);
        Duration cooldown = Duration.ofSeconds(cooldownSeconds());
        if (existing != null && now.isBefore(existing.lastNotifiedAt.plus(cooldown))) {
            existing.occurrences++;               // duplicate inside the cooldown: count it, do not notify
            existing.lastSeenAt = now;
            existing.message = message;
            return existing.dto();
        }
        Alert alert;
        if (existing != null && !existing.acknowledged) {
            alert = existing;                     // still open after the cooldown: notify again
            alert.occurrences++;
            alert.lastSeenAt = now;
            alert.lastNotifiedAt = now;
            alert.message = message;
        } else {
            alert = new Alert(type, severity, model, task, key, message, now);
            alerts.addFirst(alert);
            while (alerts.size() > MAX_ALERTS) {
                alerts.removeLast();
            }
        }
        meters.counter("pharmacy.alerts.triggered", "type", type.name(), "severity", severity).increment();
        log.warn("ALERT {} [{}] {}", type, severity, message);
        deliver(alert.dto());
        return alert.dto();
    }

    // ---------- queries and acknowledgement ----------

    public synchronized List<AlertDto> active() {
        return alerts.stream().filter(a -> !a.acknowledged).map(Alert::dto).toList();
    }

    public synchronized List<AlertDto> all() {
        return alerts.stream().map(Alert::dto).toList();
    }

    public synchronized AlertDto acknowledge(String id, String by) {
        Alert a = alerts.stream().filter(x -> x.id.equals(id)).findFirst()
                .orElseThrow(() -> ApiException.notFound("Alert not found"));
        if (!a.acknowledged) {
            a.acknowledged = true;
            a.acknowledgedBy = by;
            a.acknowledgedAt = clock.instant();
        }
        return a.dto();
    }

    // ---------- webhook ----------

    private void deliver(AlertDto alert) {
        if (webhook == null) {
            return;
        }
        try {
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("source", "zing-zing-pharmacy");
            body.put("id", alert.id());
            body.put("type", alert.type());
            body.put("severity", alert.severity());
            body.put("model", alert.model());
            body.put("task", alert.task());
            body.put("message", alert.message());
            body.put("occurrences", alert.occurrences());
            body.put("at", alert.lastSeenAt().toString());
            body.put("text", "[" + alert.severity().toUpperCase(Locale.ROOT) + "] " + alert.type() + ": " + alert.message());
            HttpRequest request = HttpRequest.newBuilder(webhook).timeout(Duration.ofSeconds(5))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(body))).build();
            http.sendAsync(request, HttpResponse.BodyHandlers.discarding()).whenComplete((res, err) -> {
                if (err != null) {
                    log.warn("Alert webhook delivery to {} failed: {}", webhook.getHost(), err.getClass().getSimpleName());
                } else if (res.statusCode() / 100 != 2) {
                    log.warn("Alert webhook {} answered HTTP {}", webhook.getHost(), res.statusCode());
                }
            });
        } catch (Exception e) {
            log.warn("Alert webhook delivery failed: {}", e.getClass().getSimpleName());
        }
    }

    static URI parseWebhook(String url) {
        if (url == null || url.isBlank()) {
            return null;
        }
        try {
            URI uri = URI.create(url.trim());
            String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
            if ((scheme.equals("https") || scheme.equals("http")) && uri.getHost() != null) {
                return uri;
            }
        } catch (IllegalArgumentException ignored) {
            // fall through
        }
        log.warn("ALERT_WEBHOOK_URL is not a valid http(s) URL; webhook delivery is disabled.");
        return null;
    }

    private int cooldownSeconds() { return Math.max(0, config.cooldownSeconds()); }
    private int window() { return Math.max(1, config.fallbackWindow()); }
    private double rateThreshold() { return config.fallbackRateThreshold() <= 0 ? 0.3 : config.fallbackRateThreshold(); }
    private int consecutive() { return Math.max(1, config.consecutiveFailures()); }
    private long latencyThreshold() { return config.highLatencyMs() <= 0 ? 5000 : config.highLatencyMs(); }
}
