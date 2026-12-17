package com.zingzing.pharmacy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import com.zingzing.pharmacy.config.AppProperties;
import com.zingzing.pharmacy.model.Medicine;
import com.zingzing.pharmacy.model.Order;
import com.zingzing.pharmacy.repository.MedicineRepository;
import com.zingzing.pharmacy.repository.OrderRepository;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("h2")
class AssistantApiIntegrationTest {

    /**
     * Stub of the Generative Language API. Behaviour per test is set through {@link #MODE}:
     * ALL_429, FIRST_429 (only 3.5 Flash-Lite is rate limited) or OK. Keys starting with
     * "AIzaTest" or "AQ.Test" are accepted; "AQ.Bad…" keys get Google's 401
     * ACCESS_TOKEN_TYPE_UNSUPPORTED answer, anything else 400 API_KEY_INVALID.
     * The way the last request carried its key is recorded in {@link #LAST_AUTH}.
     */
    static final AtomicReference<String> MODE = new AtomicReference<>("ALL_429");
    static final AtomicReference<Map<String, String>> LAST_AUTH = new AtomicReference<>(Map.of());
    static final java.util.concurrent.atomic.AtomicInteger BAD_KEY_HITS = new java.util.concurrent.atomic.AtomicInteger();
    static final HttpServer GEMINI = startStub();

    static HttpServer startStub() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/v1beta/models/", exchange -> {
                String path = exchange.getRequestURI().getPath();
                String key = exchange.getRequestHeaders().getFirst("x-goog-api-key");
                String authorization = exchange.getRequestHeaders().getFirst("Authorization");
                String query = exchange.getRequestURI().getRawQuery();
                LAST_AUTH.set(Map.of("x-goog-api-key", String.valueOf(key),
                        "authorization", String.valueOf(authorization), "query", String.valueOf(query)));
                int status;
                String body;
                if (key != null && key.startsWith("AQ.Bad")) {
                    BAD_KEY_HITS.incrementAndGet();
                    status = 401;
                    body = "{\"error\":{\"code\":401,\"message\":\"API key not valid. Please pass a valid API key.\","
                            + "\"status\":\"UNAUTHENTICATED\",\"details\":[{\"@type\":\"type.googleapis.com/google.rpc.ErrorInfo\","
                            + "\"reason\":\"ACCESS_TOKEN_TYPE_UNSUPPORTED\",\"domain\":\"googleapis.com\"}]}}";
                } else if (key == null || !(key.startsWith("AIzaTest") || key.startsWith("AQ.Test"))) {
                    status = 400;
                    body = "{\"error\":{\"code\":400,\"message\":\"API key not valid. Please pass a valid API key.\","
                            + "\"details\":[{\"reason\":\"API_KEY_INVALID\"}]}}";
                } else if ("ALL_429".equals(MODE.get())
                        || ("FIRST_429".equals(MODE.get()) && path.contains("gemini-3.5-flash-lite"))) {
                    status = 429;
                    body = "{\"error\":{\"code\":429,\"message\":\"Resource exhausted\",\"details\":[{\"retryDelay\":\"0s\"}]}}";
                } else {
                    status = 200;
                    body = "{\"candidates\":[{\"content\":{\"role\":\"model\",\"parts\":[{\"functionCall\":"
                            + "{\"name\":\"search_medicines\",\"args\":{\"query\":\"cetirizine\"}}}]}}],"
                            + "\"usageMetadata\":{\"promptTokenCount\":642,\"candidatesTokenCount\":18,\"totalTokenCount\":660}}";
                }
                byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(status, bytes.length);
                try (OutputStream os = exchange.getResponseBody()) {
                    os.write(bytes);
                }
            });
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
                () -> "jdbc:h2:mem:assistant_it;DB_CLOSE_DELAY=-1;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE");
        registry.add("app.seed.admin-password", () -> "Adm" + UUID.randomUUID());
        registry.add("app.seed.user-password", () -> "Usr" + UUID.randomUUID());
        registry.add("app.assistant.gemini-api-key", () -> "");
        registry.add("app.assistant.gemini-base-url", () -> "http://127.0.0.1:" + GEMINI.getAddress().getPort());
        registry.add("app.assistant.max-retries", () -> "1");
    }

    @Autowired
    MockMvc mvc;
    @Autowired
    ObjectMapper json;
    @Autowired
    AppProperties properties;
    @Autowired
    MedicineRepository medicineRepository;
    @Autowired
    OrderRepository orderRepository;
    @Autowired
    TransactionTemplate tx;
    @Autowired
    org.springframework.context.ApplicationContext context;

    // ---------- helpers ----------

    /** Legacy-format key: "AIza" + 35 characters (39 in total). */
    private static String legacyKey(String prefix) {
        return (prefix + UUID.randomUUID().toString().replace("-", "") + "abcdefghij").substring(0, 39);
    }

    /** Auth-key format issued by AI Studio since May 2026: "AQ." prefix, 53 characters in total. */
    private static String authKey(String prefix) {
        String body = UUID.randomUUID().toString().replace("-", "") + "_" + UUID.randomUUID().toString().replace("-", "");
        return (prefix + body).substring(0, 53);
    }

    private String login(String email, String password) throws Exception {
        String body = mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("email", email, "password", password))))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return json.readTree(body).get("token").asText();
    }

    private String adminToken() throws Exception {
        return login(properties.seed().adminEmail(), properties.seed().adminPassword());
    }

    private String freshCustomer() throws Exception {
        String email = "chat." + UUID.randomUUID().toString().substring(0, 8) + "@example.com";
        String body = mvc.perform(post("/api/auth/register").contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("fullName", "Chat Customer", "email", email,
                                "password", "Secure123x", "phone", "+91 90000 11111"))))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        return json.readTree(body).get("token").asText();
    }

    private ResultActions call(MockHttpServletRequestBuilder req, String token, Object body) throws Exception {
        req.header("Authorization", "Bearer " + token);
        if (body != null) {
            req.contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(body));
        }
        return mvc.perform(req);
    }

    private JsonNode chat(String token, String message) throws Exception {
        String body = call(post("/api/assistant/chat"), token, Map.of("message", message))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return json.readTree(body);
    }

    private JsonNode card(JsonNode response, String type) {
        for (JsonNode c : response.path("cards")) {
            if (type.equals(c.path("type").asText())) {
                return c.path("data");
            }
        }
        throw new AssertionError("No " + type + " card in " + response);
    }

    private boolean hasNotice(JsonNode response, String code) {
        for (JsonNode n : response.path("notices")) {
            if (code.equals(n.path("code").asText())) {
                return true;
            }
        }
        return false;
    }

    private int stock(String name) {
        return medicineRepository.findAll().stream().filter(m -> m.getName().equals(name)).findFirst()
                .map(Medicine::getStockQuantity).orElseThrow();
    }

    private Map<String, Object> confirmBody(boolean rxAck) {
        return Map.of("recipientName", "Chat Customer", "deliveryAddress", "12 Lake Road, Indiranagar, Bengaluru 560038",
                "contactPhone", "+91 90000 11111", "payment", Map.of("method", "COD"), "prescriptionAcknowledged", rxAck);
    }

    // ---------- tests ----------

    @Test
    void assistantRequiresSignIn() throws Exception {
        mvc.perform(get("/api/assistant/status")).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/assistant/chat").contentType(MediaType.APPLICATION_JSON).content("{\"message\":\"hi\"}"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void statusReportsFallbackModeWithoutAKey() throws Exception {
        call(get("/api/assistant/status"), freshCustomer(), null)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.engine").value("FALLBACK"))
                .andExpect(jsonPath("$.model").value("gemini-3.5-flash-lite"))
                .andExpect(jsonPath("$.keySource").value("NONE"))
                .andExpect(jsonPath("$.keyActive").value(false))
                .andExpect(jsonPath("$.models.length()").value(3))
                .andExpect(jsonPath("$.orderingEnabled").value(true));
    }

    @Test
    void searchShowsLiveStockPriceAndRxFlag() throws Exception {
        JsonNode res = chat(freshCustomer(), "Is Paracetamol in stock?");
        assertThat(res.path("engine").asText()).isEqualTo("FALLBACK");
        JsonNode meds = card(res, "medicines");
        assertThat(meds.get(0).path("name").asText()).isEqualTo("Paracetamol");
        assertThat(meds.get(0).path("stockQuantity").asInt()).isEqualTo(stock("Paracetamol"));
        assertThat(meds.get(0).has("prescriptionRequired")).isTrue();

        JsonNode rx = chat(freshCustomer(), "check amoxicillin");
        assertThat(card(rx, "medicines").get(0).path("prescriptionRequired").asBoolean()).isTrue();
        assertThat(hasNotice(rx, "RX_REQUIRED")).isTrue();
    }

    @Test
    void chatOrderIsPreviewedThenPlacedAtomicallyOnConfirmation() throws Exception {
        String token = freshCustomer();
        int paracetamol = stock("Paracetamol");
        int vitaminD = stock("Vitamin D3");

        JsonNode res = chat(token, "Order 2 strips of Paracetamol and 1 Vitamin D3");
        JsonNode preview = card(res, "orderPreview");
        assertThat(preview.path("canConfirm").asBoolean()).isTrue();
        assertThat(preview.path("lines")).hasSize(2);
        assertThat(preview.path("lines").get(0).path("name").asText()).isEqualTo("Paracetamol");
        assertThat(preview.path("lines").get(0).path("quantity").asInt()).isEqualTo(2);
        assertThat(preview.path("subtotal").decimalValue()).isEqualByComparingTo("194.00"); // 2 x 32.50 + 129.00
        assertThat(preview.path("deliveryFee").decimalValue()).isEqualByComparingTo("40.00");
        assertThat(preview.path("total").decimalValue()).isEqualByComparingTo("234.00");

        // Nothing is ordered until the customer confirms.
        assertThat(stock("Paracetamol")).isEqualTo(paracetamol);
        String previewId = preview.path("previewId").asText();

        String body = call(post("/api/assistant/orders/" + previewId + "/confirm"), token, confirmBody(false))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.cards[0].type").value("orderTracking"))
                .andExpect(jsonPath("$.cards[0].data.status").value("PLACED"))
                .andReturn().getResponse().getContentAsString();
        String tracking = json.readTree(body).at("/cards/0/data/trackingNumber").asText();
        assertThat(tracking).startsWith("ZZP");

        assertThat(stock("Paracetamol")).isEqualTo(paracetamol - 2);
        assertThat(stock("Vitamin D3")).isEqualTo(vitaminD - 1);
        tx.executeWithoutResult(s -> {
            Order o = orderRepository.findByTrackingNumberIgnoreCase(tracking).orElseThrow();
            assertThat(o.getItems()).hasSize(2);
            assertThat(o.getStatusHistory()).hasSize(1);
            assertThat(o.getStatusHistory().get(0).getStatus().name()).isEqualTo("PLACED");
            assertThat(o.getTotalAmount()).isEqualByComparingTo("234.00");
        });

        // A preview can be used once only.
        call(post("/api/assistant/orders/" + previewId + "/confirm"), token, confirmBody(false))
                .andExpect(status().isConflict());

        // Tracking and reorder see the new order.
        JsonNode tracked = chat(token, "Track my latest order");
        assertThat(card(tracked, "orderTracking").path("trackingNumber").asText()).isEqualTo(tracking);
        JsonNode reorder = chat(token, "Reorder my last order");
        JsonNode again = card(reorder, "orderPreview");
        assertThat(again.path("source").asText()).isEqualTo("Reorder of " + tracking);
        assertThat(again.path("lines")).hasSize(2);
        assertThat(again.path("canConfirm").asBoolean()).isTrue();
    }

    @Test
    void outOfStockItemsAreLeftOutAndRxNeedsAcknowledgement() throws Exception {
        String token = freshCustomer();
        JsonNode res = chat(token, "buy 1 Atorvastatin and 1 Amoxicillin");
        JsonNode preview = card(res, "orderPreview");
        assertThat(hasNotice(res, "OUT_OF_STOCK")).isTrue();
        assertThat(hasNotice(res, "RX_REQUIRED")).isTrue();
        assertThat(preview.path("prescriptionRequired").asBoolean()).isTrue();
        assertThat(preview.path("itemCount").asInt()).isEqualTo(1);

        int amox = stock("Amoxicillin");
        String previewId = preview.path("previewId").asText();
        call(post("/api/assistant/orders/" + previewId + "/confirm"), token, confirmBody(false))
                .andExpect(status().isBadRequest());
        assertThat(stock("Amoxicillin")).isEqualTo(amox);
        call(post("/api/assistant/orders/" + previewId + "/confirm"), token, confirmBody(true))
                .andExpect(status().isCreated());
        assertThat(stock("Amoxicillin")).isEqualTo(amox - 1);
    }

    private Map<String, Integer> previewLines(JsonNode preview) {
        Map<String, Integer> lines = new java.util.LinkedHashMap<>();
        preview.path("lines").forEach(l -> lines.put(l.path("name").asText(), l.path("quantity").asInt()));
        return lines;
    }

    @Test
    void naturalQuantitiesAndShorthandResolveAcrossTheCatalog() throws Exception {
        String token = freshCustomer();
        JsonNode res = chat(token, "Please order 2 ors, two pulse oximeters, nasal spray * 2, cetirizine x 3, "
                + "cough syrup 2, paracetamol 650 mg 2, a thermometer and test strips 3");
        JsonNode preview = card(res, "orderPreview");
        assertThat(preview.path("unresolved")).isEmpty();
        assertThat(previewLines(preview)).containsExactly(
                Map.entry("Oral Rehydration Salts", 2),
                Map.entry("Pulse Oximeter", 2),
                Map.entry("Saline Nasal Spray", 2),
                Map.entry("Cetirizine", 3),
                Map.entry("Cough Syrup", 2),
                Map.entry("Paracetamol", 2),
                Map.entry("Digital Thermometer", 1),
                Map.entry("Glucometer Test Strips", 3));

        JsonNode more = card(chat(token, "order vitamin c 2, vitamin d * 3, bandages x 4, spo2 and ibuprofen 3"),
                "orderPreview");
        assertThat(more.path("unresolved")).isEmpty();
        assertThat(previewLines(more)).containsExactly(
                Map.entry("Vitamin C Chewable", 2),
                Map.entry("Vitamin D3", 3),
                Map.entry("Adhesive Bandages", 4),
                Map.entry("Pulse Oximeter", 1),
                Map.entry("Ibuprofen", 3));
    }

    @Test
    void strengthNumbersAreNotOrderedAsQuantities() throws Exception {
        String token = freshCustomer();
        // "10" is Cetirizine's strength (10 mg) and "650 mg" is Paracetamol's, so each is one pack.
        JsonNode preview = card(chat(token, "order cetirizine 10 and paracetamol 650 mg"), "orderPreview");
        assertThat(previewLines(preview)).containsExactly(Map.entry("Cetirizine", 1), Map.entry("Paracetamol", 1));
        // Pack sizes stay part of the name, and a trailing count after them still counts.
        JsonNode packs = card(chat(token, "order adhesive bandages pack of 20, glucometer test strips 50 strips * 2"),
                "orderPreview");
        assertThat(previewLines(packs)).containsExactly(Map.entry("Adhesive Bandages", 1), Map.entry("Glucometer Test Strips", 2));
    }

    @Test
    void trailingQuantitiesWorkForRxAndOutOfStockItems() throws Exception {
        String token = freshCustomer();
        JsonNode res = chat(token, "order amoxicillin 2, atorvastatin 1 and azithromycin x 2");
        JsonNode preview = card(res, "orderPreview");
        assertThat(preview.path("unresolved")).isEmpty();
        assertThat(previewLines(preview)).containsExactly(
                Map.entry("Amoxicillin", 2), Map.entry("Atorvastatin", 1), Map.entry("Azithromycin", 2));
        // The out-of-stock line is shown but left out of the order.
        JsonNode atorvastatin = preview.path("lines").get(1);
        assertThat(atorvastatin.path("included").asBoolean()).isFalse();
        assertThat(atorvastatin.path("issue").asText()).isEqualTo("Out of stock");
        assertThat(preview.path("itemCount").asInt()).isEqualTo(4);
        assertThat(preview.path("prescriptionRequired").asBoolean()).isTrue();
        assertThat(hasNotice(res, "RX_REQUIRED")).isTrue();
        assertThat(hasNotice(res, "OUT_OF_STOCK")).isTrue();

        int amox = stock("Amoxicillin");
        call(post("/api/assistant/orders/" + preview.path("previewId").asText() + "/confirm"), token, confirmBody(true))
                .andExpect(status().isCreated());
        assertThat(stock("Amoxicillin")).isEqualTo(amox - 2);
    }

    @Test
    void searchUsesShorthandAndRanksTheFullNameFirst() throws Exception {
        String token = freshCustomer();
        assertThat(card(chat(token, "do you have ors?"), "medicines").get(0).path("name").asText())
                .isEqualTo("Oral Rehydration Salts");
        assertThat(card(chat(token, "is an oximeter available"), "medicines").get(0).path("name").asText())
                .isEqualTo("Pulse Oximeter");
        assertThat(card(chat(token, "price of cetirizine"), "medicines").get(0).path("name").asText())
                .isEqualTo("Cetirizine");
        assertThat(card(chat(token, "check vitamin d"), "medicines").get(0).path("name").asText())
                .isEqualTo("Vitamin D3");
    }

    @Test
    void usersCannotTrackOtherCustomersOrdersThroughChat() throws Exception {
        String owner = freshCustomer();
        JsonNode preview = card(chat(owner, "order 1 Cetirizine"), "orderPreview");
        String body = call(post("/api/assistant/orders/" + preview.path("previewId").asText() + "/confirm"), owner,
                confirmBody(false)).andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        String tracking = json.readTree(body).at("/cards/0/data/trackingNumber").asText();

        JsonNode other = chat(freshCustomer(), "where is " + tracking);
        assertThat(other.path("cards")).isEmpty();
        assertThat(hasNotice(other, "NOT_FOUND")).isTrue();
    }

    @Test
    void adminAnalyticsRunNativelyInTheAssistantAndAreRoleRestricted() throws Exception {
        String user = freshCustomer();
        String admin = adminToken();

        JsonNode inventory = chat(admin, "Run inventory audit");
        JsonNode report = card(inventory, "inventoryReport");
        assertThat(report.path("activeSkus").asInt()).isEqualTo(
                (int) medicineRepository.findAll().stream().filter(Medicine::isActive).count());
        assertThat(report.path("outOfStock").asInt()).isGreaterThanOrEqualTo(1);       // Atorvastatin is seeded at 0
        assertThat(report.path("restockSuggestions").toString()).contains("Atorvastatin");
        assertThat(report.path("byCategory").size()).isGreaterThan(3);
        assertThat(inventory.path("reply").asText()).contains("active SKUs").contains("restock");

        JsonNode sales = card(chat(admin, "show sales analytics"), "salesReport");
        assertThat(sales.path("orders").asLong()).isEqualTo(orderRepository.count());
        assertThat(sales.path("topSellers").size()).isGreaterThan(0);

        JsonNode rec = card(chat(admin, "run stock reconciliation"), "reconciliationReport");
        assertThat(rec.path("consistent").asBoolean()).as(rec.toString()).isTrue();
        assertThat(rec.path("checked").path("orders").asLong()).isEqualTo(orderRepository.count());

        JsonNode llm = chat(admin, "Show LLM metrics & alerts");
        assertThat(card(llm, "llmInsights").path("models").isArray()).isTrue();

        // Customers never get admin reports, and the REST endpoints are admin-only.
        JsonNode userChat = chat(user, "run inventory audit");
        assertThat(userChat.path("cards").toString()).doesNotContain("inventoryReport");
        call(get("/api/admin/analytics/inventory"), user, null).andExpect(status().isForbidden());
        call(get("/api/admin/analytics/sales"), admin, null).andExpect(status().isOk())
                .andExpect(jsonPath("$.revenue").exists());
        call(get("/api/admin/analytics/reconciliation"), admin, null).andExpect(status().isOk())
                .andExpect(jsonPath("$.consistent").value(true));

        JsonNode adminOrder = chat(admin, "order 2 Paracetamol");
        assertThat(adminOrder.path("cards").toString()).doesNotContain("orderPreview");
    }

    @Test
    void mpiRunnerIsGoneFromEndpointsBeansAndAssistant() throws Exception {
        String admin = adminToken();
        call(get("/api/admin/mpi/runtime"), admin, null).andExpect(status().isNotFound());
        call(post("/api/admin/mpi/jobs"), admin, Map.of("job", "INVENTORY")).andExpect(status().is4xxClientError());
        for (String cls : List.of("com.zingzing.pharmacy.service.MpiBatchService",
                "com.zingzing.pharmacy.controller.MpiController", "com.zingzing.pharmacy.dto.MpiDtos")) {
            assertThat(classExists(cls)).as(cls).isFalse();
        }
        assertThat(context.containsBean("mpiBatchService")).isFalse();
        assertThat(context.containsBean("mpiController")).isFalse();
        assertThat(context.containsBean("pharmacyAnalyticsService")).isTrue();

        call(get("/api/assistant/status"), admin, null).andExpect(jsonPath("$.mpiAvailable").doesNotExist())
                .andExpect(jsonPath("$.analyticsAvailable").value(true));
        JsonNode res = chat(admin, "Run MPI inventory audit");
        assertThat(res.toString()).doesNotContain("mpiReport").doesNotContain("MPI_FAILED");
    }

    private static boolean classExists(String name) {
        try {
            Class.forName(name);
            return true;
        } catch (ClassNotFoundException e) {
            return false;
        }
    }

    @Test
    void chatRepliesAreRecordedInTelemetryAndCanBeRated() throws Exception {
        String user = freshCustomer();
        JsonNode res = chat(user, "Order 2 Paracetamol");
        String callId = res.path("telemetryId").asText();
        assertThat(callId).isNotBlank();

        call(post("/api/assistant/feedback"), user, Map.of("callId", callId, "rating", "down", "comment", "wrong pack size"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.feedback").value("down"))
                .andExpect(jsonPath("$.model").value("built-in-fallback"))
                .andExpect(jsonPath("$.task").value("order_preview"));
        call(post("/api/assistant/feedback"), user, Map.of("callId", "nope", "rating", "down")).andExpect(status().isNotFound());
        call(post("/api/assistant/feedback"), user, Map.of("callId", callId, "rating", "meh")).andExpect(status().isBadRequest());

        // The thumbs-down shows up for admins as a quality alert they can acknowledge.
        String admin = adminToken();
        String alerts = call(get("/api/admin/alerts"), admin, null).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        JsonNode quality = null;
        for (JsonNode a : json.readTree(alerts)) {
            if (a.path("type").asText().equals("QUALITY") && a.path("message").asText().contains("wrong pack size")) {
                quality = a;
            }
        }
        assertThat(quality).as(alerts).isNotNull();
        call(post("/api/admin/alerts/" + quality.path("id").asText() + "/acknowledge"), admin, null)
                .andExpect(status().isOk()).andExpect(jsonPath("$.acknowledged").value(true));
        call(post("/api/admin/alerts/" + quality.path("id").asText() + "/acknowledge"), user, null)
                .andExpect(status().isForbidden());
    }

    @Test
    void sessionKeyIsValidatedAndNeverEchoed() throws Exception {
        String token = freshCustomer();
        call(put("/api/assistant/settings"), token, Map.of("model", "some-other-model")).andExpect(status().isBadRequest());
        call(put("/api/assistant/settings"), token, Map.of("apiKey", "not a key")).andExpect(status().isBadRequest());

        String key = legacyKey("AIzaTest");
        String body = call(put("/api/assistant/settings"), token, Map.of("apiKey", key, "model", "gemini-3.1-flash-lite"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.engine").value("GEMINI"))
                .andExpect(jsonPath("$.keySource").value("SESSION"))
                .andExpect(jsonPath("$.model").value("gemini-3.1-flash-lite"))
                .andReturn().getResponse().getContentAsString();
        assertThat(body).doesNotContain(key);
        assertThat(json.readTree(body).path("keyHint").asText()).endsWith(key.substring(key.length() - 4));

        call(put("/api/assistant/settings"), token, Map.of("clearKey", true))
                .andExpect(jsonPath("$.keySource").value("NONE"))
                .andExpect(jsonPath("$.engine").value("FALLBACK"));
    }

    @Test
    void rateLimitedModelFallsBackToNextModelThenToBuiltInParser() throws Exception {
        String token = freshCustomer();
        String key = legacyKey("AIzaTest");
        call(put("/api/assistant/settings"), token, Map.of("apiKey", key, "model", "gemini-3.5-flash-lite"))
                .andExpect(status().isOk());

        // 3.5 Flash-Lite answers 429; the next free-tier model answers with a function call.
        MODE.set("FIRST_429");
        JsonNode viaNext = chat(token, "do you have something for allergies?");
        assertThat(viaNext.path("engine").asText()).isEqualTo("GEMINI");
        assertThat(viaNext.path("model").asText()).isEqualTo("gemini-3.1-flash-lite");
        assertThat(hasNotice(viaNext, "MODEL_FALLBACK")).isTrue();
        assertThat(card(viaNext, "medicines").get(0).path("name").asText()).isEqualTo("Cetirizine");
        // Tokens: the answering call carries Gemini usageMetadata; the 429 attempt before it used none.
        var telemetry = context.getBean(com.zingzing.pharmacy.observability.LlmTelemetryService.class);
        var answered = telemetry.recent("gemini-3.1-flash-lite", com.zingzing.pharmacy.observability.LlmStatus.SUCCESS, null, 1).get(0);
        assertThat(answered.id()).isEqualTo(viaNext.path("telemetryId").asText());
        assertThat(answered.inputTokens()).isEqualTo(642);
        assertThat(answered.outputTokens()).isEqualTo(18);
        assertThat(answered.totalTokens()).isEqualTo(660);
        assertThat(telemetry.recent("gemini-3.5-flash-lite", com.zingzing.pharmacy.observability.LlmStatus.RATE_LIMITED, null, 1).get(0)
                .totalTokens()).isZero();

        // Every model is rate limited: the built-in parser still completes the request.
        MODE.set("ALL_429");
        JsonNode viaParser = chat(token, "Order 1 Vitamin D3");
        assertThat(viaParser.path("engine").asText()).isEqualTo("FALLBACK");
        assertThat(hasNotice(viaParser, "RATE_LIMIT")).isTrue();
        assertThat(card(viaParser, "orderPreview").path("canConfirm").asBoolean()).isTrue();
        var fallback = telemetry.recent(null, null, null, 1).get(0);
        assertThat(fallback.id()).isEqualTo(viaParser.path("telemetryId").asText());
        assertThat(fallback.status().name()).isEqualTo("FALLBACK");
        assertThat(fallback.totalTokens()).isZero();
    }

    @Test
    void rejectedKeyFallsBackImmediately() throws Exception {
        String token = freshCustomer();
        call(put("/api/assistant/settings"), token, Map.of("apiKey", legacyKey("AIzaWrong"))).andExpect(status().isOk());
        JsonNode res = chat(token, "track my orders");
        assertThat(res.path("engine").asText()).isEqualTo("FALLBACK");
        assertThat(hasNotice(res, "KEY_REJECTED")).isTrue();
        assertThat(notice(res, "KEY_REJECTED")).contains("invalid");
        // The built-in assistant still completed the request.
        assertThat(res.path("reply").asText()).isNotBlank();
    }

    @Test
    void settingsAcceptBothAiStudioKeyFormatsAndRejectMalformedKeys() throws Exception {
        String token = freshCustomer();

        String legacy = legacyKey("AIzaTest");
        call(put("/api/assistant/settings"), token, Map.of("apiKey", legacy))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.keySource").value("SESSION"))
                .andExpect(jsonPath("$.keyHint").value("AIza••••" + legacy.substring(legacy.length() - 4)));

        String auth = authKey("AQ.Test");
        String body = call(put("/api/assistant/settings"), token, Map.of("apiKey", "  " + auth + "\n"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.engine").value("GEMINI"))
                .andExpect(jsonPath("$.keyHint").value("AQ.••••" + auth.substring(auth.length() - 4)))
                .andReturn().getResponse().getContentAsString();
        assertThat(body).doesNotContain(auth).doesNotContain(legacy);

        for (String bad : List.of(
                "AIza" + "x".repeat(10),                 // legacy prefix, too short
                "AIza" + "x".repeat(36),                 // legacy prefix, too long
                "AQ.short",                              // auth prefix, too short
                "AQ." + "x".repeat(25) + ".x",           // auth key with a second dot
                "AQ " + "x".repeat(50),                  // space instead of the dot
                "aq." + "x".repeat(50),                  // wrong case
                "sk-" + "x".repeat(48),                  // another provider's key format
                "Bearer " + authKey("AQ.Test"))) {       // pasted with an auth scheme
            call(put("/api/assistant/settings"), token, Map.of("apiKey", bad))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("\"AQ.\"")));
        }
        // A rejected key never replaces the active one.
        call(get("/api/assistant/status"), token, null)
                .andExpect(jsonPath("$.keyHint").value("AQ.••••" + auth.substring(auth.length() - 4)));
    }

    @Test
    void authKeysAreSentInTheGoogApiKeyHeaderLikeLegacyKeys() throws Exception {
        MODE.set("OK");
        try {
            for (String key : List.of(authKey("AQ.Test"), legacyKey("AIzaTest"))) {
                String token = freshCustomer();
                call(put("/api/assistant/settings"), token, Map.of("apiKey", key)).andExpect(status().isOk());

                JsonNode res = chat(token, "anything for allergies?");
                assertThat(res.path("engine").asText()).isEqualTo("GEMINI");
                assertThat(res.path("model").asText()).isEqualTo("gemini-3.5-flash-lite");
                assertThat(card(res, "medicines").get(0).path("name").asText()).isEqualTo("Cetirizine");

                Map<String, String> auth = LAST_AUTH.get();
                assertThat(auth.get("x-goog-api-key")).isEqualTo(key);
                assertThat(auth.get("authorization")).isEqualTo("null"); // never sent as a Bearer token
                assertThat(auth.get("query")).isEqualTo("null");         // never in the URL
            }
        } finally {
            MODE.set("ALL_429");
        }
    }

    @Test
    void unsupportedAuthKeyIsExplainedAndFallsBackWithoutTryingOtherModels() throws Exception {
        String token = freshCustomer();
        call(put("/api/assistant/settings"), token, Map.of("apiKey", authKey("AQ.Bad"))).andExpect(status().isOk());

        JsonNode res = chat(token, "Order 1 Vitamin D3");
        assertThat(res.path("engine").asText()).isEqualTo("FALLBACK");
        assertThat(notice(res, "KEY_REJECTED"))
                .contains("ACCESS_TOKEN_TYPE_UNSUPPORTED")
                .contains("Generative Language API");
        assertThat(hasNotice(res, "RATE_LIMIT")).isFalse();
        assertThat(card(res, "orderPreview").path("canConfirm").asBoolean()).isTrue();

        // The next message skips Gemini entirely (no second 401 round trip) and still works in Fallback Mode.
        int hits = BAD_KEY_HITS.get();
        JsonNode next = chat(token, "Is Paracetamol in stock?");
        assertThat(BAD_KEY_HITS.get()).isEqualTo(hits);
        assertThat(next.path("engine").asText()).isEqualTo("FALLBACK");
        assertThat(notice(next, "KEY_REJECTED")).contains("ACCESS_TOKEN_TYPE_UNSUPPORTED");
        assertThat(next.path("reply").asText()).containsIgnoringCase("paracetamol");
        call(get("/api/assistant/status"), token, null).andExpect(status().isOk())
                .andExpect(jsonPath("$.engine").value("FALLBACK"))
                .andExpect(jsonPath("$.keyProblem").value(org.hamcrest.Matchers.containsString("Google AI Studio")));
    }

    private String notice(JsonNode response, String code) {
        for (JsonNode n : response.path("notices")) {
            if (code.equals(n.path("code").asText())) {
                return n.path("message").asText();
            }
        }
        throw new AssertionError("No " + code + " notice in " + response);
    }

    @Test
    void validationRejectsEmptyMessages() throws Exception {
        call(post("/api/assistant/chat"), freshCustomer(), Map.of("message", " ")).andExpect(status().isBadRequest());
    }
}
