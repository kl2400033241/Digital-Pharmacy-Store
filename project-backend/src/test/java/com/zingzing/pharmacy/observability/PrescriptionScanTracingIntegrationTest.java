package com.zingzing.pharmacy.observability;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import com.zingzing.pharmacy.dto.ObservabilityDtos.LlmCallDto;
import com.zingzing.pharmacy.service.prescription.OcrEngine;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.common.AttributeType;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter;
import io.opentelemetry.sdk.trace.data.SpanData;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.convention.TestBean;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * A prescription scan through the real controller, PrescriptionScanService, GeminiClient and
 * LlmTelemetryService, with Langfuse tracing switched on (spans captured in memory) and
 * Gemini stubbed: gemini-3.5-flash-lite answers 503 "high demand", gemini-3.1-flash-lite
 * transcribes the image and reports usageMetadata. Verifies the gen_ai.* attributes on the
 * exported spans, and that each span's trace id is the one stored in llm_call_logs.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("h2")
class PrescriptionScanTracingIntegrationTest {

    static final int PROMPT_TOKENS = 1278;
    static final int OUTPUT_TOKENS = 505;
    static final int TOTAL_TOKENS = 1783;
    static final String VISION_JSON = """
            {"legible":true,"items":[
              {"name":"Paracetamol","strength":"650 mg","quantity":2,"dosage":"1-0-1","confidence":0.93},
              {"name":"Zyntrafloxin","strength":"250 mg","quantity":1,"confidence":0.8}]}""";

    static final InMemorySpanExporter SPANS = InMemorySpanExporter.create();
    static final HttpServer GEMINI = startStub();

    /** Replaces the langfuseTracer bean: tracing on, spans exported synchronously to memory. */
    static LangfuseTracer langfuseTracer() {
        return new LangfuseTracer(SPANS);
    }

    @TestBean(name = "langfuseTracer", methodName = "langfuseTracer")
    LangfuseTracer tracer;
    @MockitoBean
    OcrEngine ocr;
    @Autowired
    MockMvc mvc;
    @Autowired
    ObjectMapper json;
    @Autowired
    LlmTelemetryService telemetry;
    @Autowired
    LlmCallLogStore store;
    @Autowired
    JdbcTemplate jdbc;

    static HttpServer startStub() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/v1beta/models/", exchange -> {
                exchange.getRequestBody().readAllBytes();
                String path = exchange.getRequestURI().getPath();
                int status;
                String body;
                if (path.contains("gemini-3.5-flash-lite")) {
                    status = 503;
                    body = "{\"error\":{\"code\":503,\"message\":\"This model is currently experiencing high demand.\","
                            + "\"status\":\"UNAVAILABLE\"}}";
                } else {
                    status = 200;
                    body = "{\"candidates\":[{\"content\":{\"role\":\"model\",\"parts\":[{\"text\":"
                            + new ObjectMapper().writeValueAsString(VISION_JSON) + "}]}}],"
                            + "\"usageMetadata\":{\"promptTokenCount\":" + PROMPT_TOKENS + ",\"candidatesTokenCount\":"
                            + OUTPUT_TOKENS + ",\"totalTokenCount\":" + TOTAL_TOKENS + "}}";
                }
                byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(status, bytes.length);
                try (OutputStream os = exchange.getResponseBody()) {
                    os.write(bytes);
                }
            });
            server.setExecutor(Executors.newCachedThreadPool());
            server.start();
            return server;
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @AfterAll
    static void stopStub() {
        GEMINI.stop(0);
    }

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url",
                () -> "jdbc:h2:mem:scan_tracing_it;DB_CLOSE_DELAY=-1;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE");
        registry.add("app.seed.admin-password", () -> "Adm" + UUID.randomUUID());
        registry.add("app.seed.user-password", () -> "Usr" + UUID.randomUUID());
        registry.add("app.assistant.gemini-api-key", () -> "");
        registry.add("app.assistant.gemini-base-url", () -> "http://127.0.0.1:" + GEMINI.getAddress().getPort());
        registry.add("app.assistant.max-retries", () -> "0");
        registry.add("app.assistant.vision-timeout-seconds", () -> "10");
        registry.add("app.assistant.vision-budget-seconds", () -> "30");
    }

    @BeforeEach
    void reset() {
        SPANS.reset();
    }

    @Test
    void successfulScanExportsGenAiUsageAttributesAndStoresTheTraceId() throws Exception {
        assertThat(tracer.enabled()).isTrue();
        String token = customer();
        mvc.perform(put("/api/assistant/settings").header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(Map.of("apiKey", key()))))
                .andExpect(status().isOk());

        String response = mvc.perform(multipart("/api/prescriptions/scan")
                        .file(new MockMultipartFile("file", "rx.png", "image/png", png()))
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        JsonNode scan = json.readTree(response);
        assertThat(scan.path("engine").asText()).isEqualTo("GEMINI_VISION");
        assertThat(scan.path("model").asText()).isEqualTo("gemini-3.1-flash-lite");
        verify(ocr, never()).extract(any(), any());

        // Two spans in order: the 503 from gemini-3.5-flash-lite, then the successful transcription.
        List<SpanData> spans = SPANS.getFinishedSpanItems();
        assertThat(spans).hasSize(2);
        assertThat(spans).allSatisfy(s -> assertThat(s.getName()).isEqualTo("llm.prescription_scan"));

        SpanData busy = spans.get(0);
        Attributes b = busy.getAttributes();
        assertThat(b.get(AttributeKey.stringKey("gen_ai.request.model"))).isEqualTo("gemini-3.5-flash-lite");
        assertThat(b.get(AttributeKey.stringKey("pharmacy.llm.status"))).isEqualTo("RATE_LIMITED");
        assertThat(busy.getStatus().getStatusCode()).isEqualTo(StatusCode.ERROR);
        assertThat(b.get(AttributeKey.longKey("gen_ai.usage.input_tokens"))).isZero();
        assertThat(b.get(AttributeKey.longKey("gen_ai.usage.output_tokens"))).isZero();
        assertThat(b.get(AttributeKey.longKey("gen_ai.usage.total_tokens"))).isZero();

        SpanData ok = spans.get(1);
        Attributes a = ok.getAttributes();
        assertThat(ok.getStatus().getStatusCode()).isEqualTo(StatusCode.OK);
        assertThat(a.get(AttributeKey.stringKey("gen_ai.system"))).isEqualTo("gemini");
        assertThat(a.get(AttributeKey.stringKey("gen_ai.operation.name"))).isEqualTo("generate_content");
        assertThat(a.get(AttributeKey.stringKey("gen_ai.request.model"))).isEqualTo("gemini-3.1-flash-lite");
        assertThat(a.get(AttributeKey.stringKey("gen_ai.response.model"))).isEqualTo("gemini-3.1-flash-lite");
        assertThat(a.get(AttributeKey.stringKey("langfuse.observation.type"))).isEqualTo("generation");
        assertThat(a.get(AttributeKey.longKey("gen_ai.usage.input_tokens"))).isEqualTo((long) PROMPT_TOKENS);
        assertThat(a.get(AttributeKey.longKey("gen_ai.usage.output_tokens"))).isEqualTo((long) OUTPUT_TOKENS);
        assertThat(a.get(AttributeKey.longKey("gen_ai.usage.total_tokens"))).isEqualTo((long) TOTAL_TOKENS);
        assertThat(a.get(AttributeKey.stringKey("pharmacy.llm.status"))).isEqualTo("SUCCESS");
        assertThat(a.get(AttributeKey.longKey("pharmacy.llm.matched_count"))).isEqualTo(1L);
        assertThat(a.get(AttributeKey.longKey("pharmacy.llm.unresolved_count"))).isEqualTo(1L);
        // Token counts are OTLP integers (Langfuse ignores string-typed usage).
        a.forEach((key, value) -> {
            if (key.getKey().startsWith("gen_ai.usage.")) {
                assertThat(key.getType()).as(key.getKey()).isEqualTo(AttributeType.LONG);
            }
        });
        // Both attempts belong to the same HTTP request.
        String requestId = a.get(AttributeKey.stringKey("pharmacy.request_id"));
        assertThat(requestId).isNotBlank().isEqualTo(b.get(AttributeKey.stringKey("pharmacy.request_id")));

        // The span is the scan's telemetry record, and its trace id is what llm_call_logs stores.
        String callId = scan.path("telemetryId").asText();
        assertThat(a.get(AttributeKey.stringKey("pharmacy.llm.call_id"))).isEqualTo(callId);
        LlmCallDto call = telemetry.recent("gemini-3.1-flash-lite", null, null, 1).get(0);
        assertThat(call.id()).isEqualTo(callId);
        assertThat(call.langfuseTraceId()).isEqualTo(ok.getTraceId());
        assertThat(call.totalTokens()).isEqualTo(TOTAL_TOKENS);

        assertThat(store.flush(Duration.ofSeconds(10))).isTrue();
        Map<String, Object> row = jdbc.queryForMap(
                "select langfuse_trace_id, input_tokens, output_tokens, total_tokens from llm_call_logs where id = ?", callId);
        assertThat(row.get("langfuse_trace_id")).isEqualTo(ok.getTraceId());
        assertThat(((Number) row.get("input_tokens")).intValue()).isEqualTo(PROMPT_TOKENS);
        assertThat(((Number) row.get("output_tokens")).intValue()).isEqualTo(OUTPUT_TOKENS);
        assertThat(((Number) row.get("total_tokens")).intValue()).isEqualTo(TOTAL_TOKENS);
    }

    // ---------- helpers ----------

    private static byte[] png() {
        byte[] b = new byte[64];
        byte[] sig = {(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A};
        System.arraycopy(sig, 0, b, 0, sig.length);
        return b;
    }

    /** A well-formed but fake AI Studio key (the stub accepts anything). */
    private static String key() {
        return ("AIzaTrace" + UUID.randomUUID().toString().replace("-", "") + "abcdefghijklmnop").substring(0, 39);
    }

    private String customer() throws Exception {
        String email = "trace." + UUID.randomUUID().toString().substring(0, 8) + "@example.com";
        String body = mvc.perform(post("/api/auth/register").contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("fullName", "Trace Customer", "email", email,
                                "password", "Secure123x", "phone", "+91 90000 33333"))))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        return json.readTree(body).get("token").asText();
    }
}
