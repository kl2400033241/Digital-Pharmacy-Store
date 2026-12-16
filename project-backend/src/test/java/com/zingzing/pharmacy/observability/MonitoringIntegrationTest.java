package com.zingzing.pharmacy.observability;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zingzing.pharmacy.config.AppProperties;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.actuate.observability.AutoConfigureObservability;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Actuator exposure, Micrometer metrics, X-Request-ID correlation, structured logs and secret scrubbing. */
@SpringBootTest
@AutoConfigureMockMvc
@AutoConfigureObservability
@ActiveProfiles("h2")
@ExtendWith(OutputCaptureExtension.class)
class MonitoringIntegrationTest {

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url",
                () -> "jdbc:h2:mem:monitoring_it;DB_CLOSE_DELAY=-1;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE");
        registry.add("app.seed.admin-password", () -> "Adm" + UUID.randomUUID());
        registry.add("app.seed.user-password", () -> "Usr" + UUID.randomUUID());
        registry.add("app.assistant.gemini-api-key", () -> "");
        registry.add("app.prescriptions.ocr-command", () -> "zzp-no-such-ocr-binary");
    }

    @Autowired
    MockMvc mvc;
    @Autowired
    ObjectMapper json;
    @Autowired
    AppProperties properties;

    private String login(String email, String password) throws Exception {
        String body = mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("email", email, "password", password))))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return json.readTree(body).get("token").asText();
    }

    private String admin() throws Exception {
        return login(properties.seed().adminEmail(), properties.seed().adminPassword());
    }

    private String user() throws Exception {
        return login(properties.seed().userEmail(), properties.seed().userPassword());
    }

    private ResultActions call(MockHttpServletRequestBuilder req, String token, Object body) throws Exception {
        if (token != null) {
            req.header("Authorization", "Bearer " + token);
        }
        if (body != null) {
            req.contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(body));
        }
        return mvc.perform(req);
    }

    @Test
    void healthIsPublicAndOtherActuatorEndpointsAreAdminOnly() throws Exception {
        mvc.perform(get("/actuator/health")).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("UP"));
        String user = user();
        String admin = admin();
        for (String path : List.of("/actuator/metrics", "/actuator/prometheus", "/actuator/info")) {
            mvc.perform(get(path)).andExpect(status().isUnauthorized());
            call(get(path), user, null).andExpect(status().isForbidden());
            call(get(path), admin, null).andExpect(status().isOk());
        }
        call(get("/actuator/info"), admin, null).andExpect(jsonPath("$.app.name").value("Zing Zing Pharmacy"));
        call(get("/actuator/env"), admin, null).andExpect(status().isNotFound());   // not exposed
    }

    @Test
    void businessMetricsArePublishedToPrometheus() throws Exception {
        String user = user();
        String admin = admin();
        JsonNode chat = json.readTree(call(post("/api/assistant/chat"), user, Map.of("message", "Order 1 Cetirizine"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        call(post("/api/assistant/feedback"), user, Map.of("callId", chat.path("telemetryId").asText(), "rating", "down"))
                .andExpect(status().isOk());

        byte[] png = Arrays.copyOf(new byte[]{(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A}, 64);
        mvc.perform(multipart("/api/prescriptions/scan").file(new MockMultipartFile("file", "rx.png", "image/png", png))
                .header("Authorization", "Bearer " + user)).andExpect(status().isOk())
                .andExpect(jsonPath("$.engine").value("LOCAL_OCR"));

        long cetirizine = json.readTree(mvc.perform(get("/api/medicines").param("search", "cetirizine"))
                .andReturn().getResponse().getContentAsString()).get(0).path("id").asLong();
        call(post("/api/orders"), user, Map.of("items", List.of(Map.of("medicineId", cetirizine, "quantity", 1)),
                "recipientName", "Metrics User", "deliveryAddress", "1 Metrics Street, Bengaluru 560001",
                "contactPhone", "+91 90000 33333", "payment", Map.of("method", "COD"))).andExpect(status().isCreated());

        String prom = call(get("/actuator/prometheus"), admin, null).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(prom).contains("pharmacy_llm_calls_seconds_count{")
                .containsPattern("pharmacy_llm_calls_seconds_count\\{[^}]*model=\"built-in-fallback\"[^}]*status=\"SUCCESS\"[^}]*task=\"order_preview\"")
                .contains("pharmacy_alerts_triggered_total{").containsPattern("type=\"QUALITY\"")
                .contains("pharmacy_prescription_scans_total{")
                // OpenMetrics reserves the "_created" suffix, so pharmacy.orders.created is exported as pharmacy_orders_total.
                .contains("pharmacy_orders_total{")
                .contains("pharmacy_http_requests_total{");
        call(get("/actuator/metrics/pharmacy.orders.created"), admin, null).andExpect(status().isOk())
                .andExpect(jsonPath("$.measurements[0].value").value(org.hamcrest.Matchers.greaterThanOrEqualTo(1.0)));
        call(get("/actuator/metrics/pharmacy.llm.calls"), admin, null).andExpect(status().isOk())
                .andExpect(jsonPath("$.availableTags[*].tag").value(org.hamcrest.Matchers.hasItems("model", "task", "status")));

        // The admin dashboard summarises the same counters plus model stats and alerts.
        call(get("/api/admin/observability"), user, null).andExpect(status().isForbidden());
        call(get("/api/admin/observability").param("model", "built-in-fallback"), admin, null).andExpect(status().isOk())
                .andExpect(jsonPath("$.health.status").value("UP"))
                .andExpect(jsonPath("$.counters.llmCalls").value(org.hamcrest.Matchers.greaterThan(0.0)))
                .andExpect(jsonPath("$.counters.ordersCreated").value(org.hamcrest.Matchers.greaterThan(0.0)))
                .andExpect(jsonPath("$.thresholds.highLatencyMs").value(5000))
                .andExpect(jsonPath("$.telemetry.models[0].model").exists())
                .andExpect(jsonPath("$.recentCalls[0].model").value("built-in-fallback"));
        call(get("/api/admin/observability/calls").param("status", "bogus"), admin, null).andExpect(status().isBadRequest());
    }

    @Test
    void requestIdIsPropagatedAndLogsAreStructuredAndScrubbed(CapturedOutput output) throws Exception {
        String user = user();
        mvc.perform(get("/api/medicines").header("X-Request-ID", "trace-abc-12345")
                        .header("Authorization", "Bearer " + user))
                .andExpect(status().isOk()).andExpect(header().string("X-Request-ID", "trace-abc-12345"));
        String generated = mvc.perform(get("/api/medicines").header("X-Request-ID", "bad id\nwith newline"))
                .andExpect(status().isOk()).andReturn().getResponse().getHeader("X-Request-ID");
        assertThat(generated).matches("[0-9a-f-]{36}");

        call(post("/api/assistant/chat").header("X-Request-ID", "trace-chat-67890"), user,
                Map.of("message", "Is Paracetamol in stock?")).andExpect(status().isOk());

        String out = output.getAll();
        String httpLine = out.lines().filter(l -> l.contains("\"requestId\":\"trace-abc-12345\"") && l.contains("\"method\""))
                .findFirst().orElseThrow(() -> new AssertionError("No request log line in:\n" + out));
        JsonNode line = json.readTree(httpLine.substring(httpLine.indexOf('{')));
        assertThat(line.path("method").asText()).isEqualTo("GET");
        assertThat(line.path("path").asText()).isEqualTo("/api/medicines");
        assertThat(line.path("status").asInt()).isEqualTo(200);
        assertThat(line.path("role").asText()).isEqualTo("USER");
        assertThat(line.has("durationMs")).isTrue();
        assertThat(line.has("timestamp")).isTrue();

        // The LLM telemetry record carries the same correlation id.
        assertThat(out.lines().anyMatch(l -> l.contains("\"event\":\"llm_call\"") && l.contains("trace-chat-67890"))).isTrue();

        // No credentials reach the application logs: not the JWT, not the seeded passwords. Only lines written
        // by the logging system are checked (MockMvc's own diagnostic dump of a failed request is not a log).
        org.slf4j.LoggerFactory.getLogger("scrub-check").info("debug Authorization: Bearer {} password={}",
                user, properties.seed().userPassword());
        List<String> logLines = output.getAll().lines()
                .filter(l -> l.startsWith("{") || l.matches("^\\d{4}-\\d{2}-\\d{2}T.*")).toList();
        assertThat(logLines).isNotEmpty();
        assertThat(String.join("\n", logLines)).doesNotContain(user)
                .doesNotContain(properties.seed().userPassword())
                .doesNotContain(properties.seed().adminPassword())
                .contains("Authorization: ***");
    }
}
