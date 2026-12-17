package com.zingzing.pharmacy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import com.zingzing.pharmacy.config.AppProperties;
import com.zingzing.pharmacy.observability.AlertService;
import com.zingzing.pharmacy.observability.LlmTelemetryService;
import com.zingzing.pharmacy.service.prescription.OcrEngine;
import io.micrometer.core.instrument.MeterRegistry;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Prescription upload: Gemini vision (stubbed) for handwriting, local OCR + catalog matcher
 * in Fallback Mode (OCR engine mocked), Rx reference at checkout, and out-of-stock /
 * unrecognized flags. Keys starting "AIzaVision" get a transcription, "AIzaJunk" a reply
 * that is not JSON, and "AQ.Bad" Google's 401 key rejection.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("h2")
class PrescriptionScanIntegrationTest {

    static final AtomicReference<String> LAST_BODY = new AtomicReference<>("");
    static final java.util.concurrent.atomic.AtomicInteger BAD_KEY_HITS = new java.util.concurrent.atomic.AtomicInteger();
    static final java.util.concurrent.atomic.AtomicInteger SLOW_HITS = new java.util.concurrent.atomic.AtomicInteger();
    static final String VISION_JSON = """
            {"legible":true,"doctor":"Dr. R. Rao","date":"14/12/2026","notes":"Review after 5 days",
             "items":[
               {"name":"Paracetamol","strength":"650 mg","quantity":2,"dosage":"1-0-1","duration":"5 days","confidence":0.93,"line":"Tab PCM 650 1-0-1 x5d (2)"},
               {"name":"Amoxicillin","strength":"500 mg","quantity":1,"dosage":"TDS","duration":"7 days","confidence":0.88},
               {"name":"Atorvastatin","strength":"10 mg","quantity":1,"dosage":"HS","confidence":0.9},
               {"name":"Zyntrafloxin","strength":"250 mg","quantity":1,"confidence":0.8},
               {"name":"Am..cl","quantity":1,"confidence":0.2,"line":"Am..cl 1-1"}
             ]}""";
    static final HttpServer GEMINI = startStub();

    static HttpServer startStub() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/v1beta/models/", exchange -> {
                String key = exchange.getRequestHeaders().getFirst("x-goog-api-key");
                LAST_BODY.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
                if (key != null && key.startsWith("AIzaSlow")) {
                    SLOW_HITS.incrementAndGet();
                    try {
                        Thread.sleep(4_000);   // longer than the 1 s vision limit configured below
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                }
                int status = 200;
                String text;
                ObjectMapper m = new ObjectMapper();
                if (key != null && key.startsWith("AQ.Bad")) {
                    BAD_KEY_HITS.incrementAndGet();
                    status = 401;
                    text = null;
                } else if (key != null && key.startsWith("AIzaJunk")) {
                    text = "Sorry, I cannot read this";
                } else {
                    text = VISION_JSON;
                }
                String body = status == 401
                        ? "{\"error\":{\"code\":401,\"message\":\"API key not valid.\",\"details\":[{\"reason\":\"ACCESS_TOKEN_TYPE_UNSUPPORTED\"}]}}"
                        : "{\"candidates\":[{\"content\":{\"role\":\"model\",\"parts\":[{\"text\":" + m.writeValueAsString(text) + "}]}}],"
                        + "\"usageMetadata\":{\"promptTokenCount\":1290,\"candidatesTokenCount\":215,\"totalTokenCount\":1505}}";
                byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(status, bytes.length);
                try (OutputStream os = exchange.getResponseBody()) {
                    os.write(bytes);
                }
            });
            server.setExecutor(java.util.concurrent.Executors.newCachedThreadPool());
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
                () -> "jdbc:h2:mem:prescription_it;DB_CLOSE_DELAY=-1;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE");
        registry.add("app.seed.admin-password", () -> "Adm" + UUID.randomUUID());
        registry.add("app.seed.user-password", () -> "Usr" + UUID.randomUUID());
        registry.add("app.assistant.gemini-api-key", () -> "");
        registry.add("app.assistant.gemini-base-url", () -> "http://127.0.0.1:" + GEMINI.getAddress().getPort());
        registry.add("app.assistant.vision-timeout-seconds", () -> "1");
        registry.add("app.assistant.vision-budget-seconds", () -> "30");
    }

    @Autowired
    MockMvc mvc;
    @Autowired
    ObjectMapper json;
    @Autowired
    AppProperties properties;
    @Autowired
    LlmTelemetryService telemetry;
    @Autowired
    AlertService alerts;
    @Autowired
    MeterRegistry meters;
    @MockitoBean
    OcrEngine ocr;

    // ---------- helpers ----------

    private static final byte[] PNG = png();

    private static byte[] png() {
        byte[] b = new byte[64];
        byte[] sig = {(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A};
        System.arraycopy(sig, 0, b, 0, sig.length);
        return b;
    }

    private static String key(String prefix) {
        return (prefix + UUID.randomUUID().toString().replace("-", "") + "abcdefghijklmnop").substring(0, 39);
    }

    private String customer() throws Exception {
        String email = "rx." + UUID.randomUUID().toString().substring(0, 8) + "@example.com";
        String body = mvc.perform(post("/api/auth/register").contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("fullName", "Rx Customer", "email", email,
                                "password", "Secure123x", "phone", "+91 90000 22222"))))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        return json.readTree(body).get("token").asText();
    }

    private String admin() throws Exception {
        String body = mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("email", properties.seed().adminEmail(),
                                "password", properties.seed().adminPassword()))))
                .andReturn().getResponse().getContentAsString();
        return json.readTree(body).get("token").asText();
    }

    private ResultActions call(MockHttpServletRequestBuilder req, String token, Object body) throws Exception {
        req.header("Authorization", "Bearer " + token);
        if (body != null) {
            req.contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(body));
        }
        return mvc.perform(req);
    }

    private ResultActions upload(String token, MockMultipartFile file) throws Exception {
        var req = multipart("/api/prescriptions/scan").file(file);
        if (token != null) {
            req.header("Authorization", "Bearer " + token);
        }
        return mvc.perform(req);
    }

    private JsonNode scan(String token, byte[] image) throws Exception {
        String body = upload(token, new MockMultipartFile("file", "rx.png", "image/png", image))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return json.readTree(body);
    }

    private JsonNode item(JsonNode scan, String name) {
        for (JsonNode i : scan.path("items")) {
            if (name.equals(i.path("name").asText())) {
                return i;
            }
        }
        throw new AssertionError("No item " + name + " in " + scan);
    }

    private boolean notice(JsonNode res, String code) {
        for (JsonNode n : res.path("notices")) {
            if (code.equals(n.path("code").asText())) {
                return true;
            }
        }
        return false;
    }

    private Map<String, Object> order(List<Map<String, Object>> items, String reference) {
        Map<String, Object> body = new HashMap<>(Map.of("items", items, "recipientName", "Rx Customer",
                "deliveryAddress", "22 Lake Road, Indiranagar, Bengaluru 560038", "contactPhone", "+91 90000 22222",
                "payment", Map.of("method", "COD")));
        if (reference != null) {
            body.put("prescriptionReference", reference);
        }
        return body;
    }

    // ---------- tests ----------

    @Test
    void uploadIsAuthenticatedTypeCheckedAndSizeLimited() throws Exception {
        upload(null, new MockMultipartFile("file", "rx.png", "image/png", PNG)).andExpect(status().isUnauthorized());
        String token = customer();
        upload(token, new MockMultipartFile("file", "rx.txt", "text/plain", "Paracetamol 650".getBytes()))
                .andExpect(status().isUnsupportedMediaType());
        // The declared type is not trusted: a PNG name with text inside is still rejected.
        upload(token, new MockMultipartFile("file", "rx.png", "image/png", "not an image at all".getBytes()))
                .andExpect(status().isUnsupportedMediaType());
        upload(token, new MockMultipartFile("file", "rx.png", "image/png", new byte[0])).andExpect(status().isBadRequest());
        byte[] big = Arrays.copyOf(PNG, 8 * 1024 * 1024 + 1);
        upload(token, new MockMultipartFile("file", "rx.png", "image/png", big))
                .andExpect(status().isPayloadTooLarge());
        upload(admin(), new MockMultipartFile("file", "rx.png", "image/png", PNG)).andExpect(status().isForbidden());

        byte[] jpeg = Arrays.copyOf(new byte[]{(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0}, 32);
        byte[] webp = Arrays.copyOf("RIFF\0\0\0\0WEBPVP8 ".getBytes(StandardCharsets.ISO_8859_1), 32);
        when(ocr.extract(any(), any())).thenReturn(new OcrEngine.OcrResult(true, List.of("Cetirizine 10 mg"), "test", null));
        assertThat(scan(token, jpeg).path("engine").asText()).isEqualTo("LOCAL_OCR");
        assertThat(scan(token, webp).path("engine").asText()).isEqualTo("LOCAL_OCR");
    }

    @Test
    void geminiVisionTranscribesHandwritingAndRxReferenceIsCheckedAtCheckout() throws Exception {
        String token = customer();
        call(put("/api/assistant/settings"), token, Map.of("apiKey", key("AIzaVision"))).andExpect(status().isOk());

        JsonNode res = scan(token, PNG);
        assertThat(res.path("engine").asText()).isEqualTo("GEMINI_VISION");
        assertThat(res.path("model").asText()).isEqualTo("gemini-3.5-flash-lite");
        assertThat(res.path("doctor").asText()).isEqualTo("Dr. R. Rao");

        // The image went to Gemini inline with a JSON response schema; the OCR fallback was not needed.
        JsonNode sent = json.readTree(LAST_BODY.get());
        JsonNode inline = sent.path("contents").get(0).path("parts").get(0).path("inlineData");
        assertThat(inline.path("mimeType").asText()).isEqualTo("image/png");
        assertThat(Base64.getDecoder().decode(inline.path("data").asText())).isEqualTo(PNG);
        assertThat(sent.path("generationConfig").path("responseMimeType").asText()).isEqualTo("application/json");
        assertThat(sent.path("generationConfig").path("responseSchema").path("properties").has("items")).isTrue();
        verify(ocr, never()).extract(any(), any());

        JsonNode para = item(res, "Paracetamol");
        assertThat(para.path("status").asText()).isEqualTo("ADDED");
        assertThat(para.path("quantity").asInt()).isEqualTo(2);
        assertThat(para.path("dosage").asText()).isEqualTo("1-0-1");
        assertThat(para.path("medicine").path("name").asText()).isEqualTo("Paracetamol");
        JsonNode amox = item(res, "Amoxicillin");
        assertThat(amox.path("status").asText()).isEqualTo("ADDED");
        assertThat(amox.path("medicine").path("prescriptionRequired").asBoolean()).isTrue();
        assertThat(item(res, "Atorvastatin").path("status").asText()).isEqualTo("OUT_OF_STOCK");
        assertThat(item(res, "Zyntrafloxin").path("status").asText()).isEqualTo("UNRECOGNIZED");
        assertThat(item(res, "Am..cl").path("reason").asText()).contains("Handwriting unclear");
        assertThat(res.path("addedCount").asInt()).isEqualTo(2);
        assertThat(res.path("reviewCount").asInt()).isEqualTo(3);
        assertThat(res.path("prescriptionRequired").asBoolean()).isTrue();
        assertThat(notice(res, "RX_ATTACHED")).isTrue();

        String reference = res.path("prescriptionReference").asText();
        assertThat(reference).startsWith("RX-");
        long paraId = para.path("medicine").path("id").asLong();
        long amoxId = amox.path("medicine").path("id").asLong();
        List<Map<String, Object>> items = List.of(Map.of("medicineId", paraId, "quantity", 2),
                Map.of("medicineId", amoxId, "quantity", 1));

        // Another customer cannot use this reference, and a made-up one is refused.
        call(post("/api/orders"), customer(), order(items, reference)).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("Upload the prescription again")));
        call(post("/api/orders"), token, order(items, "RX-NOTREAL")).andExpect(status().isBadRequest());

        call(post("/api/orders"), token, order(items, reference)).andExpect(status().isCreated())
                .andExpect(jsonPath("$.prescriptionReference").value(reference));

        // Telemetry: one successful vision call with matched and unresolved counts.
        var call = telemetry.recent("gemini-3.5-flash-lite", null, null, 1).get(0);
        assertThat(call.task().id()).isEqualTo("prescription_scan");
        assertThat(call.status().name()).isEqualTo("SUCCESS");
        assertThat(call.matchedItems()).isEqualTo(3);
        assertThat(call.unresolvedItems()).isEqualTo(2);
        assertThat(res.path("telemetryId").asText()).isEqualTo(call.id());
        // Token usage comes from Gemini's usageMetadata.
        assertThat(call.inputTokens()).isEqualTo(1290);
        assertThat(call.outputTokens()).isEqualTo(215);
        assertThat(call.totalTokens()).isEqualTo(1505);
        assertThat(meters.get("pharmacy.prescription.scans").tag("engine", "gemini_vision").counter().count()).isGreaterThan(0);
        assertThat(meters.get("pharmacy.orders.created").tag("prescription", "attached").counter().count()).isGreaterThan(0);
    }

    @Test
    void fallbackModeUsesLocalOcrAndTheCatalogMatcher() throws Exception {
        when(ocr.extract(any(), any())).thenReturn(new OcrEngine.OcrResult(true, List.of(
                "Dr. Meera Iyer MBBS", "Patient: Test", "Rx", "1. Tab Cetirizine 10mg HS x 2",
                "2. Tab Atorvastatin 10 mg OD", "3. Cap Unknownium 5mg BD", "4. Syp Cough Syrup 100ml 1 bottle"),
                "test-ocr", null));
        String token = customer();
        JsonNode res = scan(token, PNG);

        assertThat(res.path("engine").asText()).isEqualTo("LOCAL_OCR");
        assertThat(res.has("model")).isFalse();
        assertThat(notice(res, "FALLBACK_MODE")).isTrue();
        assertThat(res.path("items").size()).isEqualTo(4);               // header lines skipped
        assertThat(item(res, "Cetirizine").path("status").asText()).isEqualTo("ADDED");
        assertThat(item(res, "Cetirizine").path("quantity").asInt()).isEqualTo(2);
        assertThat(item(res, "Cetirizine").path("strength").asText()).isEqualTo("10 mg");
        assertThat(item(res, "Atorvastatin").path("status").asText()).isEqualTo("OUT_OF_STOCK");
        assertThat(item(res, "Unknownium").path("status").asText()).isEqualTo("UNRECOGNIZED");
        assertThat(item(res, "Cough Syrup").path("status").asText()).isEqualTo("ADDED");
        assertThat(res.path("prescriptionRequired").asBoolean()).isFalse();   // Atorvastatin was not added

        var call = telemetry.recent(LlmTelemetryService.BUILT_IN, null, null, 1).get(0);
        assertThat(call.task().id()).isEqualTo("prescription_scan");
        assertThat(call.status().name()).isEqualTo("SUCCESS");                // no key configured: not a fallback
        assertThat(call.matchedItems()).isEqualTo(3);
    }

    @Test
    void indianShorthandPrescriptionIsMatchedWithQuantities() throws Exception {
        when(ocr.extract(any(), any())).thenReturn(new OcrEngine.OcrResult(true, List.of(
                "Dr. A. Sample, MBBS - City Clinic", "Rx",
                "C. Amox 500 1-1-1 x5d", "T. PCM 650 1-0-1 sos", "T. Cet 10 0-0-1 x5d", "ORS x2"), "test-ocr", null));
        String token = customer();
        JsonNode res = scan(token, PNG);

        assertThat(res.path("items").size()).isEqualTo(4);
        JsonNode amox = item(res, "Amox");                 // "Amox" + 500 -> Amoxicillin 500 mg (Rx)
        assertThat(amox.path("medicine").path("name").asText()).isEqualTo("Amoxicillin");
        assertThat(amox.path("status").asText()).isEqualTo("ADDED");
        assertThat(amox.path("medicine").path("strength").asText()).isEqualTo("500 mg");
        assertThat(amox.path("quantity").asInt()).isEqualTo(2);  // 1-1-1 x 5 days = 15 capsules = 2 strips of 10
        assertThat(amox.path("dosage").asText()).isEqualTo("1-1-1");
        JsonNode pcm = item(res, "PCM");                 // PCM alias
        assertThat(pcm.path("medicine").path("name").asText()).isEqualTo("Paracetamol");
        assertThat(pcm.path("medicine").path("strength").asText()).isEqualTo("650 mg");
        assertThat(pcm.path("quantity").asInt()).isEqualTo(1);   // SOS: as needed, one strip
        JsonNode cet = item(res, "Cet");                  // "Cet" alias, not Levocetirizine
        assertThat(cet.path("medicine").path("name").asText()).isEqualTo("Cetirizine");
        assertThat(cet.path("status").asText()).isEqualTo("ADDED");
        assertThat(cet.path("medicine").path("strength").asText()).isEqualTo("10 mg");
        assertThat(cet.path("quantity").asInt()).isEqualTo(1);   // 0-0-1 x 5 days = 5 tablets = 1 strip
        JsonNode ors = item(res, "ORS");
        assertThat(ors.path("quantity").asInt()).isEqualTo(2);   // stated count wins
        assertThat(res.path("addedCount").asInt()).isEqualTo(4);
        assertThat(res.path("prescriptionRequired").asBoolean()).isTrue();
        assertThat(res.path("prescriptionReference").asText()).startsWith("RX-");
    }

    @Test
    void slowVisionTimesOutHonestlyWithoutStackingEveryModel() throws Exception {
        when(ocr.extract(any(), any())).thenReturn(new OcrEngine.OcrResult(true, List.of("Cetirizine 10 mg x 2"), "test", null));
        String token = customer();
        call(put("/api/assistant/settings"), token, Map.of("apiKey", key("AIzaSlow"))).andExpect(status().isOk());
        int before = SLOW_HITS.get();

        long t0 = System.nanoTime();
        JsonNode res = scan(token, PNG);
        long ms = (System.nanoTime() - t0) / 1_000_000;

        // Real HTTP: each call stops at the 1 s vision limit (not the 20 s chat limit), and only one more
        // model is tried after the first timeout, so the scan answers in about 2 s instead of 3 x 4 s.
        assertThat(SLOW_HITS.get() - before).isEqualTo(2);
        assertThat(ms).isLessThan(3_500);
        assertThat(res.path("engine").asText()).isEqualTo("LOCAL_OCR");
        assertThat(notice(res, "VISION_TIMEOUT")).isTrue();
        assertThat(notice(res, "VISION_UNAVAILABLE")).isFalse();
        assertThat(res.toString()).contains("timed out").doesNotContain("busy right now");
        assertThat(item(res, "Cetirizine").path("status").asText()).isEqualTo("ADDED");   // OCR fallback still works

        var calls = telemetry.recent(null, null, com.zingzing.pharmacy.observability.LlmTask.PRESCRIPTION_SCAN, 3);
        assertThat(calls.get(0).model()).isEqualTo(LlmTelemetryService.BUILT_IN);
        assertThat(calls.get(0).reason()).contains("VISION_TIMEOUT");
        assertThat(calls.subList(1, 3)).allSatisfy(c -> {
            assertThat(c.status().name()).isEqualTo("TIMEOUT");
            assertThat(c.reason()).startsWith("Timed out after");
            assertThat(c.totalTokens()).isZero();   // no usage metadata without an answer
        });
        assertThat(calls.get(0).totalTokens()).isZero();   // Fallback Mode OCR uses no tokens
    }

    @Test
    void rejectedKeyFallsBackToOcrAndRaisesAnAuthAlert() throws Exception {
        when(ocr.extract(any(), any())).thenReturn(new OcrEngine.OcrResult(true, List.of("Omeprazole 20 mg BD"), "test", null));
        String token = customer();
        call(put("/api/assistant/settings"), token, Map.of("apiKey", "AQ.Bad" + "x".repeat(47))).andExpect(status().isOk());

        JsonNode res = scan(token, PNG);
        assertThat(res.path("engine").asText()).isEqualTo("LOCAL_OCR");
        assertThat(notice(res, "KEY_REJECTED")).isTrue();
        assertThat(item(res, "Omeprazole").path("status").asText()).isEqualTo("ADDED");
        assertThat(alerts.active()).anyMatch(a -> a.type().equals("AUTH_KEY_REJECTED"));
        var fallback = telemetry.recent(LlmTelemetryService.BUILT_IN, null, null, 1).get(0);
        assertThat(fallback.status().name()).isEqualTo("FALLBACK");
        assertThat(fallback.reason()).contains("KEY_REJECTED");
        assertThat(fallback.totalTokens()).isZero();
        assertThat(telemetry.recent(null, com.zingzing.pharmacy.observability.LlmStatus.AUTH_ERROR, null, 1))
                .allSatisfy(c -> assertThat(c.totalTokens()).isZero());
        int hits = BAD_KEY_HITS.get();
        assertThat(hits).isPositive();

        // The refusal is remembered: the next scan goes straight to OCR without calling Google again.
        JsonNode again = scan(token, PNG);
        assertThat(BAD_KEY_HITS.get()).isEqualTo(hits);
        assertThat(again.path("engine").asText()).isEqualTo("LOCAL_OCR");
        assertThat(notice(again, "KEY_REJECTED")).isTrue();
        assertThat(item(again, "Omeprazole").path("status").asText()).isEqualTo("ADDED");
        call(get("/api/assistant/status"), token, null).andExpect(status().isOk())
                .andExpect(jsonPath("$.engine").value("FALLBACK"))
                .andExpect(jsonPath("$.prescriptionEngine").value("LOCAL_OCR"))
                .andExpect(jsonPath("$.keyActive").value(true))
                .andExpect(jsonPath("$.keyProblem").value(org.hamcrest.Matchers.containsString("ACCESS_TOKEN_TYPE_UNSUPPORTED")));

        // Saving the key again means "try it now": Google is asked once more.
        call(put("/api/assistant/settings"), token, Map.of("apiKey", "AQ.Bad" + "x".repeat(47))).andExpect(status().isOk());
        scan(token, PNG);
        assertThat(BAD_KEY_HITS.get()).isEqualTo(hits + 1);
    }

    @Test
    void unreadableModelRepliesTryTheNextModelThenFallBack() throws Exception {
        when(ocr.extract(any(), any())).thenReturn(new OcrEngine.OcrResult(true, List.of("Ibuprofen 400mg"), "test", null));
        String token = customer();
        call(put("/api/assistant/settings"), token, Map.of("apiKey", key("AIzaJunk"))).andExpect(status().isOk());
        JsonNode res = scan(token, PNG);
        assertThat(res.path("engine").asText()).isEqualTo("LOCAL_OCR");
        assertThat(notice(res, "VISION_UNAVAILABLE")).isTrue();
        var parseErrors = telemetry.recent(null, com.zingzing.pharmacy.observability.LlmStatus.PARSE_ERROR, null, 10);
        assertThat(parseErrors).hasSizeGreaterThanOrEqualTo(3);
        // Google answered (and billed) before the reply turned out not to be JSON: the usage is kept.
        assertThat(parseErrors.get(0).totalTokens()).isEqualTo(1505);
    }

    @Test
    void withoutOcrOrKeyTheScanAsksForManualReviewAndRaisesAQualityAlert() throws Exception {
        when(ocr.extract(any(), any())).thenReturn(new OcrEngine.OcrResult(false, List.of(), "none", "not installed"));
        JsonNode res = scan(customer(), PNG);
        assertThat(res.path("addedCount").asInt()).isZero();
        assertThat(res.path("items").get(0).path("status").asText()).isEqualTo("UNRECOGNIZED");
        assertThat(notice(res, "OCR_UNAVAILABLE")).isTrue();
        assertThat(res.path("prescriptionReference").asText()).startsWith("RX-");
        assertThat(alerts.active()).anyMatch(a -> a.type().equals("QUALITY") && "prescription_scan".equals(a.task()));
    }
}
