package com.zingzing.pharmacy.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.zingzing.pharmacy.dto.MedicineDtos.MedicineDto;
import com.zingzing.pharmacy.exception.ApiException;
import com.zingzing.pharmacy.model.Order;
import com.zingzing.pharmacy.model.OrderItem;
import com.zingzing.pharmacy.model.OrderStatusHistory;
import com.zingzing.pharmacy.observability.LlmStatus;
import com.zingzing.pharmacy.observability.LlmTelemetryService;
import com.zingzing.pharmacy.repository.OrderRepository;
import com.zingzing.pharmacy.service.OrderService;
import com.zingzing.pharmacy.service.analytics.PharmacyAnalyticsService;
import com.zingzing.pharmacy.service.assistant.MedicineMatcher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.*;

/**
 * Pharmacy tools exposed over MCP, backed by the regular Spring services. Every tool is
 * read-only: orders are previewed, never placed, and order tracking returns status and
 * items only, without customer names, addresses, phone numbers or e-mail addresses.
 */
@Service
public class McpToolService {

    /** Thrown for invalid tool arguments; reported to the client as a tool error (isError=true). */
    public static class ToolError extends RuntimeException {
        public ToolError(String message) {
            super(message);
        }
    }

    private static final int MAX_LINES = 15;

    private final MedicineMatcher matcher;
    private final OrderRepository orderRepository;
    private final PharmacyAnalyticsService analytics;
    private final LlmTelemetryService telemetry;
    private final ObjectMapper mapper;
    private final ArrayNode definitions;

    public McpToolService(MedicineMatcher matcher, OrderRepository orderRepository, PharmacyAnalyticsService analytics,
                          LlmTelemetryService telemetry, ObjectMapper mapper) {
        this.matcher = matcher;
        this.orderRepository = orderRepository;
        this.analytics = analytics;
        this.telemetry = telemetry;
        this.mapper = mapper;
        this.definitions = loadDefinitions();
    }

    public ArrayNode definitions() {
        return definitions.deepCopy();
    }

    public boolean exists(String name) {
        for (JsonNode d : definitions) {
            if (d.path("name").asText().equals(name)) {
                return true;
            }
        }
        return false;
    }

    // ---------- definitions ----------

    private ArrayNode loadDefinitions() {
        String json = """
                [
                 {"name":"search_medicines","title":"Search medicines",
                  "description":"Search the Zing Zing Pharmacy catalog by name, salt, brand or category. Returns price, live stock, stock status and whether a prescription (Rx) is required.",
                  "inputSchema":{"type":"object","properties":{
                    "query":{"type":"string","description":"Medicine name, salt, strength or category, e.g. 'paracetamol 650'"},
                    "category":{"type":"string","description":"Exact category name, e.g. 'Allergy'"},
                    "in_stock_only":{"type":"boolean","default":false},
                    "limit":{"type":"integer","minimum":1,"maximum":25,"default":10}},
                   "required":["query"],"additionalProperties":false},
                  "annotations":{"readOnlyHint":true,"openWorldHint":false}},
                 {"name":"preview_order","title":"Preview an order",
                  "description":"Price and stock-check a list of medicines without placing an order. Returns matched lines, unresolved names, subtotal, delivery fee and total.",
                  "inputSchema":{"type":"object","properties":{
                    "items":{"type":"array","minItems":1,"maxItems":15,"items":{"type":"object","properties":{
                      "name":{"type":"string"},"quantity":{"type":"integer","minimum":1,"maximum":50}},
                      "required":["name"],"additionalProperties":false}}},
                   "required":["items"],"additionalProperties":false},
                  "annotations":{"readOnlyHint":true,"openWorldHint":false}},
                 {"name":"track_order","title":"Track an order",
                  "description":"Status, milestones, location, estimated delivery and items of an order by tracking number (ZZP...). Customer contact details are never returned.",
                  "inputSchema":{"type":"object","properties":{
                    "tracking_number":{"type":"string","pattern":"^[A-Za-z0-9]{6,32}$"}},
                   "required":["tracking_number"],"additionalProperties":false},
                  "annotations":{"readOnlyHint":true,"openWorldHint":false}},
                 {"name":"get_inventory_summary","title":"Inventory summary",
                  "description":"Inventory valuation by category, in/low/out-of-stock counts and restock suggestions based on recent demand.",
                  "inputSchema":{"type":"object","properties":{},"additionalProperties":false},
                  "annotations":{"readOnlyHint":true,"openWorldHint":false}},
                 {"name":"get_sales_analytics","title":"Sales analytics",
                  "description":"Order count and revenue by status, payment status and method, top sellers and fulfilment times.",
                  "inputSchema":{"type":"object","properties":{},"additionalProperties":false},
                  "annotations":{"readOnlyHint":true,"openWorldHint":false}},
                 {"name":"reconcile_stock","title":"Reconcile stock and orders",
                  "description":"Consistency checks across orders, line totals, status history and stock, plus units committed to undelivered orders.",
                  "inputSchema":{"type":"object","properties":{},"additionalProperties":false},
                  "annotations":{"readOnlyHint":true,"openWorldHint":false}},
                 {"name":"get_llm_telemetry_and_alerts","title":"LLM telemetry and alerts",
                  "description":"Per-model performance of the pharmacy assistant (success, fallback and error rates, latency, unresolved items, feedback, best and weakest task), a mistake summary, active alerts and recent calls.",
                  "inputSchema":{"type":"object","properties":{
                    "recent_calls":{"type":"integer","minimum":0,"maximum":100,"default":20},
                    "model":{"type":"string","description":"Filter recent calls by model id"},
                    "status":{"type":"string","enum":["SUCCESS","FALLBACK","RATE_LIMITED","AUTH_ERROR","PARSE_ERROR","TIMEOUT","NETWORK_ERROR","LOW_CONFIDENCE"]}},
                   "additionalProperties":false},
                  "annotations":{"readOnlyHint":true,"openWorldHint":false}}
                ]""";
        try {
            return (ArrayNode) mapper.readTree(json);
        } catch (IOException e) {
            throw new IllegalStateException("Invalid MCP tool definitions", e);
        }
    }

    // ---------- execution ----------

    @Transactional(readOnly = true)
    public Object call(String name, JsonNode args) {
        JsonNode a = args == null || args.isNull() ? mapper.createObjectNode() : args;
        if (!a.isObject()) {
            throw new ToolError("arguments must be an object");
        }
        return switch (name) {
            case "search_medicines" -> search(a);
            case "preview_order" -> preview(a);
            case "track_order" -> track(a);
            case "get_inventory_summary" -> analytics.inventory();
            case "get_sales_analytics" -> analytics.sales();
            case "reconcile_stock" -> analytics.reconcile();
            case "get_llm_telemetry_and_alerts" -> llm(a);
            default -> throw new ToolError("Unknown tool: " + name);
        };
    }

    private Map<String, Object> search(JsonNode a) {
        String query = a.path("query").asText("").trim();
        if (query.isEmpty() || query.length() > 120) {
            throw new ToolError("query is required (1-120 characters)");
        }
        String category = a.hasNonNull("category") ? a.get("category").asText() : null;
        int limit = Math.max(1, Math.min(25, a.path("limit").asInt(10)));
        List<MedicineDto> found = matcher.search(query, category, a.path("in_stock_only").asBoolean(false), limit);
        List<Map<String, Object>> rows = new ArrayList<>();
        for (MedicineDto m : found) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", m.id());
            row.put("name", m.name());
            row.put("strength", m.strength());
            row.put("genericName", m.genericName());
            row.put("category", m.category());
            row.put("dosageForm", m.dosageForm());
            row.put("price", m.price());
            row.put("stockQuantity", m.stockQuantity());
            row.put("stockStatus", m.stockStatus());
            row.put("prescriptionRequired", m.prescriptionRequired());
            rows.add(row);
        }
        return Map.of("query", query, "count", rows.size(), "medicines", rows);
    }

    private Map<String, Object> preview(JsonNode a) {
        JsonNode items = a.path("items");
        if (!items.isArray() || items.isEmpty()) {
            throw new ToolError("items must be a non-empty array of {name, quantity}");
        }
        Map<Long, MedicineDto> medicines = new LinkedHashMap<>();
        Map<Long, Integer> quantities = new LinkedHashMap<>();
        List<Map<String, Object>> unresolved = new ArrayList<>();
        int count = 0;
        for (JsonNode item : items) {
            if (++count > MAX_LINES) {
                break;
            }
            String name = item.path("name").asText("").trim();
            int qty = Math.max(1, Math.min(50, item.path("quantity").asInt(1)));
            if (name.isEmpty()) {
                continue;
            }
            MedicineMatcher.Match match = matcher.resolve(name);
            if (match == null || match.ambiguous()) {
                Map<String, Object> u = new LinkedHashMap<>();
                u.put("query", name);
                u.put("quantity", qty);
                u.put("reason", match == null ? "Not found in the catalog" : "Several medicines match");
                u.put("suggestions", (match == null ? matcher.search(name, null, false, 3)
                        : concat(match.best(), match.alternatives())).stream()
                        .map(m -> m.name() + (m.strength() != null ? " " + m.strength() : "")).limit(4).toList());
                unresolved.add(u);
                continue;
            }
            medicines.put(match.best().id(), match.best());
            quantities.merge(match.best().id(), qty, Integer::sum);
        }
        List<Map<String, Object>> lines = new ArrayList<>();
        BigDecimal subtotal = BigDecimal.ZERO;
        boolean rx = false;
        for (Map.Entry<Long, Integer> e : quantities.entrySet()) {
            MedicineDto m = medicines.get(e.getKey());
            int qty = e.getValue();
            String issue = qty > 50 ? "At most 50 units of one medicine per order"
                    : m.stockQuantity() <= 0 ? "Out of stock"
                    : m.stockQuantity() < qty ? "Only " + m.stockQuantity() + " left" : null;
            BigDecimal lineTotal = m.price().multiply(BigDecimal.valueOf(qty)).setScale(2, RoundingMode.HALF_UP);
            Map<String, Object> line = new LinkedHashMap<>();
            line.put("medicineId", m.id());
            line.put("name", m.name() + (m.strength() != null ? " " + m.strength() : ""));
            line.put("unitPrice", m.price());
            line.put("quantity", qty);
            line.put("lineTotal", lineTotal);
            line.put("stock", m.stockQuantity());
            line.put("prescriptionRequired", m.prescriptionRequired());
            line.put("included", issue == null);
            if (issue != null) {
                line.put("issue", issue);
            } else {
                subtotal = subtotal.add(lineTotal);
                rx |= m.prescriptionRequired();
            }
            lines.add(line);
        }
        BigDecimal fee = subtotal.signum() == 0 || subtotal.compareTo(OrderService.FREE_DELIVERY_THRESHOLD) >= 0
                ? BigDecimal.ZERO.setScale(2) : OrderService.DELIVERY_FEE;
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("lines", lines);
        result.put("unresolved", unresolved);
        result.put("subtotal", subtotal.setScale(2, RoundingMode.HALF_UP));
        result.put("deliveryFee", fee);
        result.put("total", subtotal.add(fee).setScale(2, RoundingMode.HALF_UP));
        result.put("freeDeliveryThreshold", OrderService.FREE_DELIVERY_THRESHOLD);
        result.put("prescriptionRequired", rx);
        result.put("note", "Preview only. Orders are placed by customers in the Zing Zing Pharmacy app.");
        return result;
    }

    private static List<MedicineDto> concat(MedicineDto first, List<MedicineDto> rest) {
        List<MedicineDto> all = new ArrayList<>();
        all.add(first);
        all.addAll(rest);
        return all;
    }

    private Map<String, Object> track(JsonNode a) {
        String tracking = a.path("tracking_number").asText("").trim();
        if (!tracking.matches("^[A-Za-z0-9]{6,32}$")) {
            throw new ToolError("tracking_number must be 6-32 letters or digits, e.g. ZZP260101ABCDEF");
        }
        Order o = orderRepository.findByTrackingNumberIgnoreCase(tracking)
                .orElseThrow(() -> new ToolError("No order with tracking number " + tracking.toUpperCase(Locale.ROOT)));
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("trackingNumber", o.getTrackingNumber());
        result.put("status", o.getStatus());
        result.put("currentLocation", o.getCurrentLocation());
        result.put("estimatedDelivery", o.getEstimatedDelivery());
        result.put("placedAt", o.getPlacedAt());
        result.put("paymentMethod", o.getPaymentMethod());
        result.put("paymentStatus", o.getPaymentStatus());
        result.put("totalAmount", o.getTotalAmount());
        List<Map<String, Object>> items = new ArrayList<>();
        for (OrderItem i : o.getItems()) {
            items.add(Map.of("name", i.getMedicineName(), "quantity", i.getQuantity(), "lineTotal", i.getLineTotal()));
        }
        result.put("items", items);
        List<Map<String, Object>> history = new ArrayList<>();
        for (OrderStatusHistory h : o.getStatusHistory()) {
            Map<String, Object> step = new LinkedHashMap<>();
            step.put("status", h.getStatus());
            step.put("at", h.getChangedAt());
            step.put("location", h.getLocation());
            step.put("note", h.getNote());
            history.add(step);
        }
        result.put("history", history);
        return result;
    }

    private Map<String, Object> llm(JsonNode a) {
        int recent = Math.max(0, Math.min(100, a.path("recent_calls").asInt(20)));
        LlmStatus status = null;
        if (a.hasNonNull("status")) {
            try {
                status = LlmStatus.valueOf(a.get("status").asText().trim().toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException e) {
                throw new ToolError("status must be one of " + Arrays.toString(LlmStatus.values()));
            }
        }
        String model = a.hasNonNull("model") ? a.get("model").asText() : null;
        Map<String, Object> result = new LinkedHashMap<>();
        var summary = telemetry.summary();
        result.put("recordedCalls", summary.recordedCalls());
        result.put("models", summary.models());
        result.put("mistakes", summary.mistakes());
        result.put("activeAlerts", summary.activeAlerts());
        result.put("recentCalls", recent == 0 ? List.of() : telemetry.recent(model, status, null, recent));
        return result;
    }

    /** Converts a tool failure from a service into a tool error message. */
    static String message(Exception e) {
        return e instanceof ToolError || e instanceof ApiException ? e.getMessage() : "The tool failed unexpectedly.";
    }
}
