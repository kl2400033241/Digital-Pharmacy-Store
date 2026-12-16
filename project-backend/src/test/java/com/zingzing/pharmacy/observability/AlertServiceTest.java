package com.zingzing.pharmacy.observability;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import com.zingzing.pharmacy.config.AppProperties;
import com.zingzing.pharmacy.dto.ObservabilityDtos.AlertDto;
import com.zingzing.pharmacy.dto.ObservabilityDtos.LlmCallDto;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

class AlertServiceTest {

    private SimpleMeterRegistry meters;
    private AlertService alerts;
    private final List<LlmCallDto> window = new ArrayList<>();
    private Instant now = Instant.parse("2026-12-16T10:00:00Z");

    @BeforeEach
    void setUp() {
        meters = new SimpleMeterRegistry();
        alerts = service("");
    }

    private AlertService service(String webhook) {
        AlertService s = new AlertService(new AppProperties(null, null, null, null, null,
                new AppProperties.Alerts(webhook, 300, 10, 0.3, 3, 5000)), meters, new ObjectMapper());
        s.setClock(Clock.fixed(now, ZoneOffset.UTC));
        return s;
    }

    private void advance(Duration d) {
        now = now.plus(d);
        alerts.setClock(Clock.fixed(now, ZoneOffset.UTC));
    }

    private LlmCallDto call(String model, LlmTask task, long ms, LlmStatus status, int matched, int unresolved) {
        LlmCallDto c = new LlmCallDto("c" + window.size(), now, null, model, task, ms, status, matched, unresolved,
                status == LlmStatus.AUTH_ERROR ? "ACCESS_TOKEN_TYPE_UNSUPPORTED" : null, null);
        window.add(c);
        alerts.onCall(c, List.copyOf(window));
        return c;
    }

    private double triggered(String type) {
        var c = meters.find("pharmacy.alerts.triggered").tag("type", type).counter();
        return c == null ? 0 : c.count();
    }

    @Test
    void authRejectionAlertsImmediatelyAndIsDeduplicatedWithinCooldown() {
        call("gemini-3.5-flash-lite", LlmTask.SEARCH, 200, LlmStatus.AUTH_ERROR, 0, 0);
        assertThat(alerts.active()).singleElement().satisfies(a -> {
            assertThat(a.type()).isEqualTo("AUTH_KEY_REJECTED");
            assertThat(a.severity()).isEqualTo("critical");
            assertThat(a.message()).contains("ACCESS_TOKEN_TYPE_UNSUPPORTED");
        });

        call("gemini-3.5-flash-lite", LlmTask.SEARCH, 200, LlmStatus.AUTH_ERROR, 0, 0);
        AlertDto auth = alerts.active().stream().filter(a -> a.type().equals("AUTH_KEY_REJECTED")).findFirst().orElseThrow();
        assertThat(auth.occurrences()).isEqualTo(2);
        assertThat(triggered("AUTH_KEY_REJECTED")).isEqualTo(1);       // the duplicate did not re-notify

        advance(Duration.ofSeconds(301));
        call("gemini-3.5-flash-lite", LlmTask.SEARCH, 200, LlmStatus.AUTH_ERROR, 0, 0);
        assertThat(triggered("AUTH_KEY_REJECTED")).isEqualTo(2);       // still open after the cooldown: notify again
        assertThat(alerts.all().stream().filter(a -> a.type().equals("AUTH_KEY_REJECTED")).count()).isEqualTo(1);
    }

    @Test
    void providerFailuresDoNotRaiseQualityAlerts() {
        call("gemini-3.5-flash-lite", LlmTask.PRESCRIPTION_SCAN, 300, LlmStatus.AUTH_ERROR, 0, 0);
        call("gemini-3.1-flash-lite", LlmTask.PRESCRIPTION_SCAN, 300, LlmStatus.PARSE_ERROR, 0, 0);
        assertThat(alerts.active()).noneMatch(a -> a.type().equals("QUALITY"));
        call(LlmTelemetryService.BUILT_IN, LlmTask.PRESCRIPTION_SCAN, 20, LlmStatus.FALLBACK, 0, 1);
        assertThat(alerts.active()).anyMatch(a -> a.type().equals("QUALITY"));
    }

    @Test
    void acknowledgedAlertsOpenAFreshAlertAfterTheCooldown() {
        call("gemini-3.8-flash", LlmTask.SEARCH, 6200, LlmStatus.SUCCESS, 1, 0);
        AlertDto latency = alerts.active().get(0);
        assertThat(latency.type()).isEqualTo("HIGH_LATENCY");
        assertThat(alerts.acknowledge(latency.id(), "admin@example.com").acknowledged()).isTrue();
        assertThat(alerts.active()).isEmpty();

        call("gemini-3.8-flash", LlmTask.SEARCH, 7000, LlmStatus.SUCCESS, 1, 0);   // inside cooldown: suppressed
        assertThat(alerts.active()).isEmpty();
        advance(Duration.ofMinutes(6));
        call("gemini-3.8-flash", LlmTask.SEARCH, 7000, LlmStatus.SUCCESS, 1, 0);
        assertThat(alerts.active()).singleElement().satisfies(a -> assertThat(a.id()).isNotEqualTo(latency.id()));
    }

    @Test
    void latencyAtOrBelowThresholdAndBuiltInRunsDoNotAlert() {
        call("gemini-3.8-flash", LlmTask.SEARCH, 5000, LlmStatus.SUCCESS, 1, 0);
        call(LlmTelemetryService.BUILT_IN, LlmTask.SEARCH, 9000, LlmStatus.SUCCESS, 1, 0);
        assertThat(alerts.active()).isEmpty();
    }

    @Test
    void fallbackSpikeTriggersOnRateOverTheWindow() {
        for (int i = 0; i < 7; i++) {
            call("gemini-3.5-flash-lite", LlmTask.SEARCH, 300, LlmStatus.SUCCESS, 1, 0);
        }
        call("gemini-3.5-flash-lite", LlmTask.SEARCH, 300, LlmStatus.RATE_LIMITED, 0, 0);
        call("gemini-3.5-flash-lite", LlmTask.SEARCH, 300, LlmStatus.SUCCESS, 1, 0);
        call(LlmTelemetryService.BUILT_IN, LlmTask.SEARCH, 3, LlmStatus.FALLBACK, 1, 0);
        assertThat(alerts.active()).isEmpty();                          // 2 of 10 = 20%

        call("gemini-3.5-flash-lite", LlmTask.SEARCH, 300, LlmStatus.RATE_LIMITED, 0, 0);
        call(LlmTelemetryService.BUILT_IN, LlmTask.SEARCH, 3, LlmStatus.FALLBACK, 1, 0);
        assertThat(alerts.active()).singleElement().satisfies(a -> {
            assertThat(a.type()).isEqualTo("FALLBACK_SPIKE");
            assertThat(a.message()).contains("4 of the last 10");
        });
    }

    @Test
    void fallbackSpikeTriggersOnConsecutiveFailures() {
        call("gemini-3.5-flash-lite", LlmTask.SEARCH, 300, LlmStatus.RATE_LIMITED, 0, 0);
        call("gemini-3.1-flash-lite", LlmTask.SEARCH, 300, LlmStatus.PARSE_ERROR, 0, 0);
        assertThat(alerts.active()).isEmpty();
        call(LlmTelemetryService.BUILT_IN, LlmTask.SEARCH, 2, LlmStatus.FALLBACK, 1, 0);
        assertThat(alerts.active()).singleElement().satisfies(a -> assertThat(a.message()).contains("3 consecutive"));
    }

    @Test
    void builtInRunsWithoutAKeyNeverCountAsFallbacks() {
        for (int i = 0; i < 15; i++) {
            call(LlmTelemetryService.BUILT_IN, LlmTask.SEARCH, 2, LlmStatus.SUCCESS, 1, 0);
        }
        assertThat(alerts.active()).isEmpty();
    }

    @Test
    void qualityAlertForZeroMatchScansAndOrdersAndNegativeFeedback() {
        call("gemini-3.5-flash-lite", LlmTask.PRESCRIPTION_SCAN, 900, LlmStatus.LOW_CONFIDENCE, 0, 3);
        call(LlmTelemetryService.BUILT_IN, LlmTask.ORDER_PREVIEW, 4, LlmStatus.LOW_CONFIDENCE, 0, 2);
        call(LlmTelemetryService.BUILT_IN, LlmTask.ORDER_PREVIEW, 4, LlmStatus.SUCCESS, 2, 0);    // fine
        LlmCallDto search = call("gemini-3.8-flash", LlmTask.SEARCH, 300, LlmStatus.SUCCESS, 1, 0);
        alerts.onNegativeFeedback(search, "ADMIN", "suggested the wrong strength");

        List<AlertDto> quality = alerts.active().stream().filter(a -> a.type().equals("QUALITY")).toList();
        assertThat(quality).hasSize(3);
        assertThat(quality).anyMatch(a -> a.message().contains("prescription scan") && a.task().equals("prescription_scan"));
        assertThat(quality).anyMatch(a -> a.message().contains("An admin") && a.message().contains("wrong strength"));
    }

    @Test
    void webhookReceivesAlertsAsJson() throws Exception {
        CountDownLatch received = new CountDownLatch(1);
        AtomicReference<String> body = new AtomicReference<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/hook", ex -> {
            body.set(new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            ex.sendResponseHeaders(204, -1);
            ex.close();
            received.countDown();
        });
        server.start();
        try {
            alerts = service("http://127.0.0.1:" + server.getAddress().getPort() + "/hook");
            assertThat(alerts.thresholds().webhookConfigured()).isTrue();
            call("gemini-3.5-flash-lite", LlmTask.SEARCH, 100, LlmStatus.AUTH_ERROR, 0, 0);
            assertThat(received.await(5, TimeUnit.SECONDS)).isTrue();
            assertThat(body.get()).contains("\"type\":\"AUTH_KEY_REJECTED\"").contains("\"severity\":\"critical\"");
        } finally {
            server.stop(0);
        }
        assertThat(AlertService.parseWebhook("ftp://example.com")).isNull();
        assertThat(AlertService.parseWebhook("not a url")).isNull();
    }
}
