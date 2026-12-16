package com.zingzing.pharmacy.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zingzing.pharmacy.model.Order;
import com.zingzing.pharmacy.repository.OrderRepository;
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

import java.util.*;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** MCP over Streamable HTTP with MCP_SERVER_TOKEN configured. */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("h2")
class McpServerIntegrationTest {

    static final String TOKEN = "mcp-test-" + UUID.randomUUID();

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url",
                () -> "jdbc:h2:mem:mcp_it;DB_CLOSE_DELAY=-1;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE");
        registry.add("app.seed.admin-password", () -> "Adm" + UUID.randomUUID());
        registry.add("app.seed.user-password", () -> "Usr" + UUID.randomUUID());
        registry.add("app.assistant.gemini-api-key", () -> "");
        registry.add("app.mcp.token", () -> TOKEN);
    }

    @Autowired
    MockMvc mvc;
    @Autowired
    ObjectMapper json;
    @Autowired
    OrderRepository orderRepository;

    private int nextId = 1;

    private ResultActions send(Object message, String token) throws Exception {
        var req = post("/mcp").contentType(MediaType.APPLICATION_JSON)
                .accept(MediaType.APPLICATION_JSON, MediaType.TEXT_EVENT_STREAM)
                .content(message instanceof String s ? s : json.writeValueAsString(message));
        if (token != null) {
            req.header("Authorization", "Bearer " + token);
        }
        return mvc.perform(req);
    }

    private JsonNode rpc(String method, Object params) throws Exception {
        Map<String, Object> msg = new LinkedHashMap<>();
        msg.put("jsonrpc", "2.0");
        msg.put("id", nextId++);
        msg.put("method", method);
        if (params != null) {
            msg.put("params", params);
        }
        String body = send(msg, TOKEN).andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andReturn().getResponse().getContentAsString();
        JsonNode res = json.readTree(body);
        assertThat(res.path("jsonrpc").asText()).isEqualTo("2.0");
        return res;
    }

    private JsonNode tool(String name, Map<String, Object> args) throws Exception {
        JsonNode res = rpc("tools/call", Map.of("name", name, "arguments", args));
        assertThat(res.has("error")).as(res.toString()).isFalse();
        return res.path("result");
    }

    @Test
    void initializeNegotiatesProtocolAndAdvertisesTools() throws Exception {
        String body = send(Map.of("jsonrpc", "2.0", "id", 1, "method", "initialize", "params", Map.of(
                        "protocolVersion", "2025-03-26", "capabilities", Map.of(),
                        "clientInfo", Map.of("name", "test-client", "version", "1.0"))), TOKEN)
                .andExpect(status().isOk())
                .andExpect(header().exists("Mcp-Session-Id"))
                .andReturn().getResponse().getContentAsString();
        JsonNode init = json.readTree(body);
        assertThat(init.path("id").asInt()).isEqualTo(1);
        assertThat(init.path("result").path("protocolVersion").asText()).isEqualTo("2025-03-26");
        assertThat(init.path("result").path("capabilities").has("tools")).isTrue();
        assertThat(init.path("result").path("serverInfo").path("name").asText()).isEqualTo("zing-zing-pharmacy");

        JsonNode unknownVersion = rpc("initialize", Map.of("protocolVersion", "1999-01-01"));
        assertThat(unknownVersion.path("result").path("protocolVersion").asText()).isEqualTo(McpServerController.LATEST_PROTOCOL);

        send(Map.of("jsonrpc", "2.0", "method", "notifications/initialized"), TOKEN).andExpect(status().isAccepted());
        assertThat(rpc("ping", null).path("result").isObject()).isTrue();

        JsonNode tools = rpc("tools/list", Map.of()).path("result").path("tools");
        List<String> names = new ArrayList<>();
        tools.forEach(t -> {
            names.add(t.path("name").asText());
            assertThat(t.path("inputSchema").path("type").asText()).isEqualTo("object");
            assertThat(t.path("description").asText()).isNotBlank();
        });
        assertThat(names).containsExactlyInAnyOrder("search_medicines", "preview_order", "track_order",
                "get_inventory_summary", "get_sales_analytics", "reconcile_stock", "get_llm_telemetry_and_alerts");
    }

    @Test
    void toolsCallReturnsTextAndStructuredContent() throws Exception {
        JsonNode search = tool("search_medicines", Map.of("query", "paracetamol", "in_stock_only", true));
        assertThat(search.path("isError").asBoolean()).isFalse();
        assertThat(search.path("content").get(0).path("type").asText()).isEqualTo("text");
        assertThat(search.path("content").get(0).path("text").asText()).contains("Paracetamol");
        assertThat(search.path("structuredContent").path("medicines").get(0).path("name").asText()).isEqualTo("Paracetamol");

        JsonNode preview = tool("preview_order", Map.of("items", List.of(
                Map.of("name", "cetirizine", "quantity", 2), Map.of("name", "atorvastatin", "quantity", 1),
                Map.of("name", "notamedicine", "quantity", 1)))).path("structuredContent");
        assertThat(preview.path("lines").size()).isEqualTo(2);
        assertThat(preview.path("unresolved").get(0).path("query").asText()).isEqualTo("notamedicine");
        assertThat(preview.path("total").decimalValue()).isPositive();
        assertThat(preview.toString()).contains("Out of stock");

        Order seeded = orderRepository.findAll().get(0);
        JsonNode tracked = tool("track_order", Map.of("tracking_number", seeded.getTrackingNumber().toLowerCase()));
        String text = tracked.toString();
        assertThat(tracked.path("structuredContent").path("trackingNumber").asText()).isEqualTo(seeded.getTrackingNumber());
        assertThat(tracked.path("structuredContent").path("history").size()).isGreaterThan(0);
        assertThat(text).doesNotContain("@").doesNotContain(seeded.getContactPhone())
                .doesNotContain(seeded.getDeliveryAddress());

        assertThat(tool("get_inventory_summary", Map.of()).path("structuredContent").path("activeSkus").asInt()).isPositive();
        assertThat(tool("get_sales_analytics", Map.of()).path("structuredContent").has("revenue")).isTrue();
        assertThat(tool("reconcile_stock", Map.of()).path("structuredContent").path("consistent").asBoolean()).isTrue();
        JsonNode llm = tool("get_llm_telemetry_and_alerts", Map.of("recent_calls", 5)).path("structuredContent");
        assertThat(llm.has("models")).isTrue();
        assertThat(llm.has("activeAlerts")).isTrue();
        assertThat(llm.has("mistakes")).isTrue();
    }

    @Test
    void errorsFollowJsonRpcAndToolErrorConventions() throws Exception {
        JsonNode missing = tool("track_order", Map.of("tracking_number", "ZZP000000NOPE"));
        assertThat(missing.path("isError").asBoolean()).isTrue();
        assertThat(missing.path("content").get(0).path("text").asText()).contains("No order");
        assertThat(tool("search_medicines", Map.of()).path("isError").asBoolean()).isTrue();

        assertThat(rpc("tools/call", Map.of("name", "drop_tables")).path("error").path("code").asInt())
                .isEqualTo(McpServerController.INVALID_PARAMS);
        assertThat(rpc("resources/list", Map.of()).path("error").path("code").asInt())
                .isEqualTo(McpServerController.METHOD_NOT_FOUND);

        send("{not json", TOKEN).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value(McpServerController.PARSE_ERROR));
        send("[{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"ping\"}]", TOKEN).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value(McpServerController.INVALID_REQUEST));
        send(Map.of("jsonrpc", "1.0", "id", 5, "method", "ping"), TOKEN).andExpect(status().isBadRequest());
    }

    @Test
    void bearerTokenIsRequired() throws Exception {
        Map<String, Object> ping = Map.of("jsonrpc", "2.0", "id", 1, "method", "ping");
        send(ping, null).andExpect(status().isUnauthorized())
                .andExpect(header().string("WWW-Authenticate", org.hamcrest.Matchers.startsWith("Bearer")))
                .andExpect(jsonPath("$.error.code").value(McpServerController.UNAUTHORIZED));
        send(ping, TOKEN + "x").andExpect(status().isUnauthorized());
        send(ping, "eyJhbGciOiJIUzI1NiJ9.e30.abc").andExpect(status().isUnauthorized());
        send(ping, TOKEN).andExpect(status().isOk());

        mvc.perform(post("/mcp").contentType(MediaType.APPLICATION_JSON).header("Authorization", "Bearer " + TOKEN)
                .header("Origin", "https://evil.example").content(json.writeValueAsString(ping)))
                .andExpect(status().isForbidden());
        mvc.perform(get("/mcp").header("Authorization", "Bearer " + TOKEN)).andExpect(status().isMethodNotAllowed());
    }
}
