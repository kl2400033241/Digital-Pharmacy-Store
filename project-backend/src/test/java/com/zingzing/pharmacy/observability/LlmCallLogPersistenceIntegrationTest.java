package com.zingzing.pharmacy.observability;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zingzing.pharmacy.config.AppProperties;
import com.zingzing.pharmacy.dto.ObservabilityDtos.LlmCallDto;
import com.zingzing.pharmacy.dto.ObservabilityDtos.ModelStats;
import com.zingzing.pharmacy.dto.ObservabilityDtos.TelemetrySummary;
import com.zingzing.pharmacy.model.LlmCallLog;
import com.zingzing.pharmacy.repository.LlmCallLogRepository;
import io.micrometer.core.instrument.MeterRegistry;
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * llm_call_logs: every call is persisted after scrubbing, with its token usage, and the admin
 * observability views read it back, so history survives a restart (simulated with a fresh
 * telemetry service that has an empty in-memory window but the same database).
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("h2")
class LlmCallLogPersistenceIntegrationTest {

    private static final String KEY = "AI" + "zaSyA1234567890abcdefghijklmnopqrstu";

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url",
                () -> "jdbc:h2:mem:llm_logs_it;DB_CLOSE_DELAY=-1;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE");
        registry.add("app.seed.admin-password", () -> "Adm" + UUID.randomUUID());
        registry.add("app.seed.user-password", () -> "Usr" + UUID.randomUUID());
        registry.add("app.assistant.gemini-api-key", () -> "");
        // Langfuse unset: tracing must stay off without any startup error.
        registry.add("app.langfuse.base-url", () -> "");
        registry.add("app.langfuse.public-key", () -> "");
        registry.add("app.langfuse.secret-key", () -> "");
    }

    @Autowired
    LlmTelemetryService telemetry;
    @Autowired
    LlmCallLogStore store;
    @Autowired
    LlmCallLogRepository repository;
    @Autowired
    LangfuseTracer tracer;
    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    MeterRegistry meters;
    @Autowired
    AlertService alerts;
    @Autowired
    ObjectMapper json;
    @Autowired
    MockMvc mvc;
    @Autowired
    AppProperties properties;

    @BeforeEach
    void flushPending() {
        assertThat(store.flush(Duration.ofSeconds(10))).isTrue();
    }

    @Test
    void tableHasTokenColumnsWithZeroDefaultsAndIndexes() {
        List<String> columns = jdbc.queryForList(
                "select lower(column_name) from information_schema.columns where lower(table_name) = 'llm_call_logs'",
                String.class);
        assertThat(columns).contains("id", "request_id", "task", "model", "status", "latency_ms", "input_tokens",
                "output_tokens", "total_tokens", "matched_count", "unresolved_count", "reason", "langfuse_trace_id",
                "created_at");

        // A row written without token values gets 0 from the column defaults.
        String id = UUID.randomUUID().toString();
        jdbc.update("insert into llm_call_logs (id, task, model, status, latency_ms, created_at) "
                + "values (?, 'search', 'defaults-check', 'SUCCESS', 1, current_timestamp)", id);
        Map<String, Object> row = jdbc.queryForMap(
                "select input_tokens, output_tokens, total_tokens, matched_count, unresolved_count from llm_call_logs where id = ?", id);
        assertThat(row.values()).allSatisfy(v -> assertThat(((Number) v).intValue()).isZero());
        jdbc.update("delete from llm_call_logs where id = ?", id);

        List<String> indexes = jdbc.queryForList(
                "select lower(index_name) from information_schema.indexes where lower(table_name) = 'llm_call_logs'",
                String.class);
        assertThat(indexes).contains("idx_llm_call_logs_created_at", "idx_llm_call_logs_task_status",
                "idx_llm_call_logs_request_id", "idx_llm_call_logs_total_tokens");
    }

    @Test
    void callsArePersistedScrubbedWithTokenUsage() {
        MDC.put(LlmTelemetryService.MDC_REQUEST_ID, "req-persist-1");
        LlmCallDto call;
        try {
            call = telemetry.record("gemini-3.5-flash-lite", LlmTask.ORDER_PREVIEW, 640, LlmStatus.SUCCESS, 2, 1,
                    "x-goog-api-key: " + KEY + " Authorization: Bearer eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiIxIn0.c2lnbmF0dXJl"
                            + " password=hunter2secret DB_PASSWORD=pg-Secret-1 for jane.doe@example.com",
                    new TokenUsage(812, 64, 900));
        } finally {
            MDC.clear();
        }
        assertThat(store.flush(Duration.ofSeconds(10))).isTrue();

        LlmCallLog row = repository.findById(call.id()).orElseThrow();
        assertThat(row.getRequestId()).isEqualTo("req-persist-1");
        assertThat(row.getTask()).isEqualTo("order_preview");
        assertThat(row.getModel()).isEqualTo("gemini-3.5-flash-lite");
        assertThat(row.getStatus()).isEqualTo("SUCCESS");
        assertThat(row.getLatencyMs()).isEqualTo(640);
        assertThat(row.getMatchedCount()).isEqualTo(2);
        assertThat(row.getUnresolvedCount()).isEqualTo(1);
        assertThat(row.getInputTokens()).isEqualTo(812);
        assertThat(row.getOutputTokens()).isEqualTo(64);
        assertThat(row.getTotalTokens()).isEqualTo(900);
        assertThat(row.getLangfuseTraceId()).isNull();   // Langfuse not configured
        assertThat(row.getCreatedAt()).isNotNull();
        assertThat(row.getReason())
                .doesNotContain("zaSyA1234567890")
                .doesNotContain("eyJhbGciOiJIUzI1NiJ9")
                .doesNotContain("hunter2secret")
                .doesNotContain("pg-Secret-1")
                .doesNotContain("jane.doe@example.com")
                .contains("***");

        // Nothing secret anywhere in the table.
        String all = String.join("\n", jdbc.queryForList("select coalesce(reason, '') from llm_call_logs", String.class));
        assertThat(all).doesNotContain("zaSyA1234567890").doesNotContain("hunter2secret").doesNotContain("@example.com");
    }

    @Test
    void fallbackErrorAndTimeoutCallsStoreZeroTokens() {
        LlmCallDto fallback = telemetry.record(LlmTelemetryService.BUILT_IN, LlmTask.SEARCH, 3, LlmStatus.FALLBACK, 1, 0,
                "Fallback Mode after RATE_LIMIT");
        LlmCallDto timeout = telemetry.record("gemini-3.8-flash", LlmTask.PRESCRIPTION_SCAN, 60_000, LlmStatus.TIMEOUT,
                0, 0, "Timed out after 60 s", null);
        LlmCallDto rateLimited = telemetry.record("gemini-3.1-flash-lite", LlmTask.GENERAL_CHAT, 120,
                LlmStatus.RATE_LIMITED, 0, 0, "HTTP 429", TokenUsage.NONE);
        assertThat(store.flush(Duration.ofSeconds(10))).isTrue();

        for (LlmCallDto c : List.of(fallback, timeout, rateLimited)) {
            LlmCallLog row = repository.findById(c.id()).orElseThrow();
            assertThat(row.getInputTokens()).isZero();
            assertThat(row.getOutputTokens()).isZero();
            assertThat(row.getTotalTokens()).isZero();
            assertThat(row.getStatus()).isEqualTo(c.status().name());
        }
    }

    @Test
    void observabilityReadsSurviveARestart() throws Exception {
        String marker = "restart-model-" + UUID.randomUUID().toString().substring(0, 8);
        LlmCallDto first = telemetry.record(marker, LlmTask.SEARCH, 200, LlmStatus.SUCCESS, 1, 0, null,
                new TokenUsage(100, 20, 120));
        Thread.sleep(5);   // distinct timestamps, so "newest first" is well defined
        telemetry.record(marker, LlmTask.SEARCH, 400, LlmStatus.LOW_CONFIDENCE, 0, 2, "2 requested item(s) did not match",
                new TokenUsage(150, 30, 180));
        Thread.sleep(5);
        telemetry.record(marker, LlmTask.ADMIN_ANALYTICS, 900, LlmStatus.PARSE_ERROR, 0, 0, "empty reply");
        assertThat(store.flush(Duration.ofSeconds(10))).isTrue();

        // A new process: empty in-memory window, same database.
        LlmTelemetryService restarted = new LlmTelemetryService(meters, alerts, json, store, LangfuseTracer.disabled());

        List<LlmCallDto> recent = restarted.recent(marker, null, null, 10);
        assertThat(recent).hasSize(3);
        assertThat(recent.get(recent.size() - 1).id()).isEqualTo(first.id());   // newest first
        assertThat(restarted.recent(marker, LlmStatus.LOW_CONFIDENCE, null, 10)).singleElement()
                .satisfies(c -> {
                    assertThat(c.unresolvedItems()).isEqualTo(2);
                    assertThat(c.totalTokens()).isEqualTo(180);
                });
        assertThat(restarted.recent(marker.toUpperCase(), null, LlmTask.ADMIN_ANALYTICS, 10)).hasSize(1);

        TelemetrySummary summary = restarted.summary();
        assertThat(summary.persistent()).isTrue();
        assertThat(summary.tokens().persisted()).isTrue();
        assertThat(summary.recordedCalls()).isGreaterThanOrEqualTo(3);
        assertThat(summary.tokens().totalTokens()).isGreaterThanOrEqualTo(300);
        ModelStats m = summary.models().stream().filter(s -> s.model().equals(marker)).findFirst().orElseThrow();
        assertThat(m.calls()).isEqualTo(3);
        assertThat(m.inputTokens()).isEqualTo(250);
        assertThat(m.outputTokens()).isEqualTo(50);
        assertThat(m.totalTokens()).isEqualTo(300);
        assertThat(m.avgTotalTokens()).isEqualTo(100.0);
        assertThat(m.tasks()).anySatisfy(t -> {
            assertThat(t.task()).isEqualTo(LlmTask.SEARCH);
            assertThat(t.totalTokens()).isEqualTo(300);
        });

        // A reply from before the restart can still be rated.
        assertThat(restarted.feedback(first.id(), "up", null, "USER").feedback()).isEqualTo("up");

        // And the admin REST endpoints serve the persisted rows with token metrics.
        String admin = login(properties.seed().adminEmail(), properties.seed().adminPassword());
        JsonNode calls = json.readTree(mvc.perform(get("/api/admin/observability/calls").param("model", marker)
                        .header("Authorization", "Bearer " + admin))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertThat(calls).hasSize(3);
        assertThat(calls.get(2).path("totalTokens").asInt()).isEqualTo(120);
        assertThat(calls.get(2).path("inputTokens").asInt()).isEqualTo(100);
        JsonNode dashboard = json.readTree(mvc.perform(get("/api/admin/observability")
                        .header("Authorization", "Bearer " + admin))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertThat(dashboard.path("telemetry").path("tokens").path("totalTokens").asLong()).isGreaterThanOrEqualTo(300);
        assertThat(dashboard.path("telemetry").path("persistent").asBoolean()).isTrue();
    }

    @Test
    void tracedCallsStoreTheirLangfuseTraceIdInTheTable() {
        InMemorySpanExporter spans = InMemorySpanExporter.create();
        LangfuseTracer traced = new LangfuseTracer(spans);
        try {
            LlmTelemetryService tracing = new LlmTelemetryService(meters, alerts, json, store, traced);
            LlmCallDto call = tracing.record("gemini-3.1-flash-lite", LlmTask.PRESCRIPTION_SCAN, 5968, LlmStatus.SUCCESS,
                    5, 0, null, new TokenUsage(1278, 430, 1708));
            assertThat(store.flush(Duration.ofSeconds(10))).isTrue();

            String traceId = spans.getFinishedSpanItems().get(0).getTraceId();
            assertThat(call.langfuseTraceId()).isEqualTo(traceId);
            String stored = jdbc.queryForObject("select langfuse_trace_id from llm_call_logs where id = ?", String.class,
                    call.id());
            assertThat(stored).isEqualTo(traceId).matches("[0-9a-f]{32}");
            assertThat(jdbc.queryForObject("select total_tokens from llm_call_logs where id = ?", Integer.class, call.id()))
                    .isEqualTo(1708);
        } finally {
            traced.shutdown();
        }
    }

    @Test
    void langfuseIsDisabledWithoutEnvAndPrometheusMetersStillWork() throws Exception {
        assertThat(tracer.enabled()).isFalse();
        assertThat(tracer.export(telemetry.record("gemini-3.5-flash-lite", LlmTask.SEARCH, 10, LlmStatus.SUCCESS, 1, 0,
                null, new TokenUsage(10, 5, 15)))).isNull();
        assertThat(meters.find("pharmacy.llm.calls").tag("task", "search").timers()).isNotEmpty();
        assertThat(meters.get("pharmacy.llm.tokens").tag("type", "input").tag("model", "gemini-3.5-flash-lite")
                .counter().count()).isGreaterThanOrEqualTo(10);
        mvc.perform(get("/actuator/health")).andExpect(status().isOk());
    }

    private String login(String email, String password) throws Exception {
        String body = mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("email", email, "password", password))))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return json.readTree(body).get("token").asText();
    }
}
