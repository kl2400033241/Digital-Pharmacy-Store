package com.zingzing.pharmacy.mcp;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.UUID;

/**
 * Model Context Protocol server over Streamable HTTP (JSON-RPC 2.0). Each POST carries
 * one request or notification and is answered with a single JSON response
 * (notifications get 202 Accepted). Supported methods: initialize, ping, tools/list,
 * tools/call, plus the notifications/initialized notification. The server offers no
 * server-initiated stream, so GET answers 405 as the transport allows.
 */
@RestController
@RequestMapping("/mcp")
public class McpServerController {

    static final String LATEST_PROTOCOL = "2025-06-18";
    static final List<String> SUPPORTED_PROTOCOLS = List.of("2025-06-18", "2025-03-26", "2024-11-05");
    static final String SESSION_HEADER = "Mcp-Session-Id";
    private static final Logger log = LoggerFactory.getLogger(McpServerController.class);

    // JSON-RPC error codes
    static final int PARSE_ERROR = -32700;
    static final int INVALID_REQUEST = -32600;
    static final int METHOD_NOT_FOUND = -32601;
    static final int INVALID_PARAMS = -32602;
    static final int INTERNAL_ERROR = -32603;
    static final int UNAUTHORIZED = -32001;

    private final McpAccessPolicy access;
    private final McpToolService tools;
    private final ObjectMapper mapper;

    public McpServerController(McpAccessPolicy access, McpToolService tools, ObjectMapper mapper) {
        this.access = access;
        this.tools = tools;
        this.mapper = mapper;
    }

    @PostMapping(produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<JsonNode> handle(@RequestBody(required = false) String body, HttpServletRequest request) {
        McpAccessPolicy.Decision decision = access.check(request);
        if (!decision.allowed()) {
            ResponseEntity.BodyBuilder res = ResponseEntity.status(decision.status());
            if (decision.status() == HttpStatus.UNAUTHORIZED) {
                res.header(HttpHeaders.WWW_AUTHENTICATE, "Bearer realm=\"zing-zing-pharmacy-mcp\"");
            }
            return res.body(error(null, UNAUTHORIZED, decision.message()));
        }

        JsonNode message;
        try {
            message = body == null || body.isBlank() ? null : mapper.readTree(body);
        } catch (JsonProcessingException e) {
            return ResponseEntity.badRequest().body(error(null, PARSE_ERROR, "Parse error: body is not valid JSON"));
        }
        if (message == null || message.isArray()) {
            return ResponseEntity.badRequest().body(error(null, INVALID_REQUEST,
                    message == null ? "Empty request" : "Batch requests are not supported; send one message per POST"));
        }
        JsonNode id = message.get("id");
        if (!message.isObject() || !"2.0".equals(message.path("jsonrpc").asText()) || !message.path("method").isTextual()) {
            return ResponseEntity.badRequest().body(error(id, INVALID_REQUEST, "Expected a JSON-RPC 2.0 request"));
        }
        if (id == null || id.isNull()) {
            return ResponseEntity.accepted().build(); // notification, e.g. notifications/initialized
        }
        if (!id.isTextual() && !id.isIntegralNumber()) {
            return ResponseEntity.badRequest().body(error(null, INVALID_REQUEST, "id must be a string or integer"));
        }

        String method = message.get("method").asText();
        JsonNode params = message.path("params");
        return switch (method) {
            case "initialize" -> ResponseEntity.ok().header(SESSION_HEADER, UUID.randomUUID().toString())
                    .body(result(id, initialize(params)));
            case "ping" -> ResponseEntity.ok(result(id, mapper.createObjectNode()));
            case "tools/list" -> ResponseEntity.ok(result(id, mapper.createObjectNode().set("tools", tools.definitions())));
            case "tools/call" -> ResponseEntity.ok(callTool(id, params));
            default -> ResponseEntity.ok(error(id, METHOD_NOT_FOUND, "Method not found: " + method));
        };
    }

    @GetMapping
    public ResponseEntity<JsonNode> stream(HttpServletRequest request) {
        McpAccessPolicy.Decision decision = access.check(request);
        if (!decision.allowed()) {
            return ResponseEntity.status(decision.status()).body(error(null, UNAUTHORIZED, decision.message()));
        }
        return ResponseEntity.status(HttpStatus.METHOD_NOT_ALLOWED).header(HttpHeaders.ALLOW, "POST").build();
    }

    @DeleteMapping
    public ResponseEntity<Void> endSession() {
        return ResponseEntity.status(HttpStatus.METHOD_NOT_ALLOWED).header(HttpHeaders.ALLOW, "POST").build();
    }

    private ObjectNode initialize(JsonNode params) {
        String requested = params.path("protocolVersion").asText("");
        ObjectNode r = mapper.createObjectNode();
        r.put("protocolVersion", SUPPORTED_PROTOCOLS.contains(requested) ? requested : LATEST_PROTOCOL);
        r.putObject("capabilities").putObject("tools").put("listChanged", false);
        r.putObject("serverInfo").put("name", "zing-zing-pharmacy").put("title", "Zing Zing Pharmacy")
                .put("version", "1.0.0");
        r.put("instructions", "Read-only pharmacy tools: search the medicine catalog, preview order pricing and stock, "
                + "track orders by tracking number, and view inventory, sales, reconciliation and assistant LLM "
                + "telemetry. Orders cannot be placed through MCP.");
        return r;
    }

    private JsonNode callTool(JsonNode id, JsonNode params) {
        String name = params.path("name").asText("");
        if (name.isEmpty() || !tools.exists(name)) {
            return error(id, INVALID_PARAMS, "Unknown tool: " + name);
        }
        ObjectNode r = mapper.createObjectNode();
        try {
            JsonNode structured = mapper.valueToTree(tools.call(name, params.get("arguments")));
            r.putArray("content").addObject().put("type", "text")
                    .put("text", mapper.writerWithDefaultPrettyPrinter().writeValueAsString(structured));
            if (structured.isObject()) {
                r.set("structuredContent", structured);
            }
            r.put("isError", false);
        } catch (Exception e) {
            if (!(e instanceof McpToolService.ToolError)) {
                log.warn("MCP tool {} failed: {}", name, e.getClass().getSimpleName());
            }
            r.putArray("content").addObject().put("type", "text").put("text", McpToolService.message(e));
            r.put("isError", true);
        }
        return result(id, r);
    }

    private ObjectNode result(JsonNode id, JsonNode result) {
        ObjectNode r = mapper.createObjectNode().put("jsonrpc", "2.0");
        r.set("id", id);
        r.set("result", result);
        return r;
    }

    private ObjectNode error(JsonNode id, int code, String message) {
        ObjectNode r = mapper.createObjectNode().put("jsonrpc", "2.0");
        r.set("id", id == null ? mapper.nullNode() : id);
        r.putObject("error").put("code", code).put("message", message);
        return r;
    }
}
