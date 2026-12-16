package com.zingzing.pharmacy.service.assistant;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.zingzing.pharmacy.dto.AssistantDtos.*;
import com.zingzing.pharmacy.dto.MedicineDtos.MedicineDto;
import com.zingzing.pharmacy.dto.AnalyticsDtos.InventoryReport;
import com.zingzing.pharmacy.dto.AnalyticsDtos.ReconciliationReport;
import com.zingzing.pharmacy.dto.AnalyticsDtos.RestockSuggestion;
import com.zingzing.pharmacy.dto.AnalyticsDtos.SalesReport;
import com.zingzing.pharmacy.dto.ObservabilityDtos.ModelStats;
import com.zingzing.pharmacy.dto.ObservabilityDtos.TelemetrySummary;
import com.zingzing.pharmacy.dto.OrderDtos.OrderDto;
import com.zingzing.pharmacy.dto.OrderDtos.OrderItemDto;
import com.zingzing.pharmacy.dto.OrderSummaryDto;
import com.zingzing.pharmacy.exception.ApiException;
import com.zingzing.pharmacy.model.User;
import com.zingzing.pharmacy.repository.UserRepository;
import com.zingzing.pharmacy.security.AppUserPrincipal;
import com.zingzing.pharmacy.service.MedicineService;
import com.zingzing.pharmacy.observability.LlmTelemetryService;
import com.zingzing.pharmacy.service.analytics.PharmacyAnalyticsService;
import com.zingzing.pharmacy.service.OrderService;
import com.zingzing.pharmacy.service.assistant.AssistantSessionStore.PendingOrder;
import com.zingzing.pharmacy.service.assistant.AssistantSessionStore.Session;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.text.NumberFormat;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.*;

/**
 * Executes assistant tools with full server-side validation. Gemini function
 * calls and the built-in intent parser both end up here, so role checks,
 * ownership checks and stock rules never depend on what the model decides.
 */
@Component
public class AssistantToolExecutor {

    /**
     * A tool result. matched / unresolved count the medicines the request named that
     * were found in the catalog or not; they feed the per-model mistake analytics.
     */
    public record ToolOutcome(String reply, List<Card> cards, List<Notice> notices, List<String> suggestions,
                              int matched, int unresolved) {
        public ToolOutcome(String reply, List<Card> cards, List<Notice> notices, List<String> suggestions) {
            this(reply, cards, notices, suggestions, 0, 0);
        }

        static ToolOutcome text(String reply, List<String> suggestions) {
            return new ToolOutcome(reply, List.of(), List.of(), suggestions);
        }
    }

    /** numberMayBeStrength: the count came from a trailing bare number that could be the strength instead. */
    private record Requested(String query, int quantity, Long medicineId, boolean numberMayBeStrength) {
    }

    private static boolean isStrengthNumber(int value, String strength) {
        if (strength == null) {
            return false;
        }
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("\\d+").matcher(strength);
        while (m.find()) {
            if (m.group().equals(String.valueOf(value))) {
                return true;
            }
        }
        return false;
    }

    private static final int MAX_LINES = 15;
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("d MMM").withZone(ZoneId.of("Asia/Kolkata"));
    private static final Map<String, String> STATUS_LABELS = Map.of("PLACED", "placed", "VERIFIED", "verified by the pharmacist",
            "PACKED", "packed", "OUT_FOR_DELIVERY", "out for delivery", "DELIVERED", "delivered");

    private final MedicineMatcher matcher;
    private final MedicineService medicineService;
    private final OrderService orderService;
    private final UserRepository userRepository;
    private final PharmacyAnalyticsService analytics;
    private final LlmTelemetryService telemetry;
    private final ObjectMapper mapper;
    private final ArrayNode userTools;
    private final ArrayNode adminTools;

    public AssistantToolExecutor(MedicineMatcher matcher, MedicineService medicineService, OrderService orderService,
                                 UserRepository userRepository, PharmacyAnalyticsService analytics,
                                 LlmTelemetryService telemetry, ObjectMapper mapper) {
        this.matcher = matcher;
        this.medicineService = medicineService;
        this.orderService = orderService;
        this.userRepository = userRepository;
        this.analytics = analytics;
        this.telemetry = telemetry;
        this.mapper = mapper;
        this.userTools = declarations(SEARCH, PREVIEW, TRACK, REORDER);
        this.adminTools = declarations(SEARCH, TRACK, INVENTORY, SALES, RECONCILE, LLM_INSIGHTS);
    }

    // ---------- compact function declarations (kept small to save tokens) ----------

    private static final String SEARCH = """
            {"name":"search_medicines","description":"Find medicines with price, live stock and prescription flag.",
             "parameters":{"type":"OBJECT","properties":{"query":{"type":"STRING","description":"name, salt, category or strength"},
             "category":{"type":"STRING"},"in_stock_only":{"type":"BOOLEAN"}},"required":["query"]}}""";
    private static final String PREVIEW = """
            {"name":"preview_order","description":"Price and stock-check medicines the customer wants to order. Shows a confirmation card; never places the order.",
             "parameters":{"type":"OBJECT","properties":{"items":{"type":"ARRAY","items":{"type":"OBJECT",
             "properties":{"name":{"type":"STRING"},"quantity":{"type":"INTEGER"}},"required":["name","quantity"]}}},"required":["items"]}}""";
    private static final String TRACK = """
            {"name":"track_orders","description":"Order status and history. Give tracking_number, or latest=true for the most recent order, or nothing for recent orders.",
             "parameters":{"type":"OBJECT","properties":{"tracking_number":{"type":"STRING"},"latest":{"type":"BOOLEAN"}}}}""";
    private static final String REORDER = """
            {"name":"reorder_last_order","description":"Preview reordering the customer's last order (or a given one) at current prices and stock.",
             "parameters":{"type":"OBJECT","properties":{"tracking_number":{"type":"STRING"}}}}""";
    private static final String INVENTORY = """
            {"name":"inventory_audit","description":"Inventory valuation by category, stock health (in/low/out of stock) and restock suggestions from recent demand."}""";
    private static final String SALES = """
            {"name":"sales_analytics","description":"Orders and revenue by status, payment status and method, top sellers and fulfilment times."}""";
    private static final String RECONCILE = """
            {"name":"stock_reconciliation","description":"Consistency checks across orders, items, totals, status history and stock, plus units committed to open orders."}""";
    private static final String LLM_INSIGHTS = """
            {"name":"llm_insights","description":"Assistant model performance: per-model success, fallback and latency, mistakes and active alerts."}""";

    private ArrayNode declarations(String... json) {
        ArrayNode array = mapper.createArrayNode();
        for (String j : json) {
            try {
                array.add(mapper.readTree(j));
            } catch (IOException e) {
                throw new IllegalStateException("Invalid tool declaration", e);
            }
        }
        return array;
    }

    public ArrayNode declarationsFor(AppUserPrincipal principal) {
        return principal.isAdmin() ? adminTools : userTools;
    }

    // ---------- dispatch ----------

    public ToolOutcome execute(String tool, JsonNode args, AppUserPrincipal principal, Session session) {
        JsonNode a = args == null ? mapper.createObjectNode() : args;
        try {
            return switch (tool) {
                case "search_medicines" -> search(a, principal);
                case "preview_order" -> previewOrder(a, principal, session);
                case "track_orders" -> track(a, principal);
                case "reorder_last_order" -> reorder(a, principal, session);
                case "inventory_audit" -> inventoryAudit(principal);
                case "sales_analytics" -> salesAnalytics(principal);
                case "stock_reconciliation" -> reconciliation(principal);
                case "llm_insights" -> llmInsights(principal);
                default -> help(principal);
            };
        } catch (ApiException e) {
            String level = e.getStatus() == HttpStatus.NOT_FOUND ? "info" : "warning";
            return new ToolOutcome(e.getMessage(), List.of(), List.of(new Notice(level, e.getStatus().name(), e.getMessage())),
                    defaultSuggestions(principal));
        }
    }

    public ToolOutcome help(AppUserPrincipal principal) {
        String reply = principal.isAdmin()
                ? "I can check medicine stock, track any order, audit inventory, show sales analytics, reconcile stock and show LLM metrics and alerts. What would you like?"
                : "I can check medicine availability and prices, prepare an order for you to confirm, track your orders and reorder your last order. What would you like?";
        return ToolOutcome.text(reply, defaultSuggestions(principal));
    }

    public List<String> defaultSuggestions(AppUserPrincipal principal) {
        return principal.isAdmin()
                ? List.of("Run inventory audit", "Show sales analytics", "Run stock reconciliation", "Show LLM metrics & alerts")
                : List.of("Check medicine stock", "Order 2 Paracetamol and 1 Vitamin D3", "Track my latest order",
                "Reorder last prescription");
    }

    // ---------- search ----------

    private ToolOutcome search(JsonNode a, AppUserPrincipal principal) {
        String query = a.path("query").asText("").trim();
        String category = a.path("category").asText(null);
        boolean inStockOnly = a.path("in_stock_only").asBoolean(false);
        List<MedicineDto> found = matcher.search(query, category, inStockOnly, 8);
        if (found.isEmpty()) {
            return new ToolOutcome("I couldn't find \"" + query + "\" in our catalog. Try the medicine name, its salt or a category.",
                    List.of(), List.of(new Notice("info", "NOT_FOUND", "No catalog match for \"" + query + "\".")),
                    List.of("Check medicine stock", "Show pain relief medicines"), 0, query.isBlank() ? 0 : 1);
        }
        List<Notice> notices = new ArrayList<>();
        if (found.stream().anyMatch(MedicineDto::prescriptionRequired)) {
            notices.add(new Notice("info", "RX_REQUIRED",
                    "Items marked Rx need a valid prescription. Our pharmacist verifies it before dispatch."));
        }
        if (found.stream().anyMatch(m -> m.stockQuantity() <= 0)) {
            notices.add(new Notice("warning", "OUT_OF_STOCK", "Some matching items are currently out of stock."));
        }
        String reply;
        if (query.isBlank()) {
            reply = "Here are some medicines from our catalog. Ask about a specific one, e.g. \"Is Cetirizine in stock?\"";
        } else if (found.size() == 1) {
            MedicineDto m = found.get(0);
            reply = describe(m) + (m.prescriptionRequired() ? " It needs a prescription." : "");
        } else {
            reply = "I found " + found.size() + " medicines matching \"" + query + "\". " + describe(found.get(0));
        }
        List<String> suggestions = new ArrayList<>();
        MedicineDto first = found.get(0);
        if (!principal.isAdmin() && first.stockQuantity() > 0) {
            suggestions.add("Order 1 " + first.name());
        }
        suggestions.add(principal.isAdmin() ? "Run inventory audit" : "Track my latest order");
        return new ToolOutcome(reply, List.of(new Card("medicines", found)), notices, suggestions, 1, 0);
    }

    private static String describe(MedicineDto m) {
        String name = m.name() + (m.strength() != null ? " " + m.strength() : "");
        return switch (m.stockStatus()) {
            case "OUT_OF_STOCK" -> name + " is out of stock right now (" + rupees(m.price()) + ").";
            case "LOW_STOCK" -> name + " is running low: " + m.stockQuantity() + " left at " + rupees(m.price()) + ".";
            default -> name + " is in stock (" + m.stockQuantity() + " units) at " + rupees(m.price()) + ".";
        };
    }

    // ---------- order preview ----------

    private ToolOutcome previewOrder(JsonNode a, AppUserPrincipal principal, Session session) {
        if (principal.isAdmin()) {
            return adminCannotOrder();
        }
        List<Requested> requested = new ArrayList<>();
        for (JsonNode item : a.path("items")) {
            String name = item.path("name").asText("").trim();
            if (!name.isEmpty() && requested.size() < MAX_LINES) {
                requested.add(new Requested(name, Math.max(1, item.path("quantity").asInt(1)), null,
                        item.path(IntentParser.NUMBER_MAY_BE_STRENGTH).asBoolean(false)));
            }
        }
        if (requested.isEmpty()) {
            return ToolOutcome.text("Which medicines would you like? For example: \"Order 2 Paracetamol and 1 Vitamin D3\".",
                    List.of("Order 2 Paracetamol and 1 Vitamin D3", "Check medicine stock"));
        }
        return buildPreview(requested, "Chat order", principal, session);
    }

    private ToolOutcome reorder(JsonNode a, AppUserPrincipal principal, Session session) {
        if (principal.isAdmin()) {
            return adminCannotOrder();
        }
        String tracking = a.path("tracking_number").asText("").trim();
        OrderDto past;
        if (!tracking.isEmpty()) {
            past = orderService.track(tracking, principal);
        } else {
            List<OrderSummaryDto> orders = orderService.list(principal);
            if (orders.isEmpty()) {
                return ToolOutcome.text("You haven't placed any orders yet, so there's nothing to reorder.",
                        List.of("Check medicine stock", "Order 2 Paracetamol and 1 Vitamin D3"));
            }
            past = orderService.get(orders.get(0).id(), principal);
        }
        List<Requested> requested = new ArrayList<>();
        for (OrderItemDto item : past.items()) {
            requested.add(new Requested(item.medicineName(), item.quantity(), item.medicineId(), false));
        }
        return buildPreview(requested, "Reorder of " + past.trackingNumber(), principal, session);
    }

    private ToolOutcome buildPreview(List<Requested> requested, String source, AppUserPrincipal principal, Session session) {
        Map<Long, MedicineDto> medicines = new LinkedHashMap<>();
        Map<Long, Integer> quantities = new LinkedHashMap<>();
        List<UnresolvedItem> unresolved = new ArrayList<>();

        for (Requested r : requested) {
            MedicineDto m = null;
            if (r.medicineId() != null) {
                try {
                    m = medicineService.get(r.medicineId(), false);
                } catch (ApiException e) {
                    unresolved.add(new UnresolvedItem(r.query(), r.quantity(), "No longer sold", List.of()));
                    continue;
                }
            } else {
                MedicineMatcher.Match match = matcher.resolve(r.query());
                if (match == null) {
                    unresolved.add(new UnresolvedItem(r.query(), r.quantity(), "Not found in our catalog",
                            matcher.search(r.query(), null, false, 3).stream().map(MedicineToolText::label).toList()));
                    continue;
                }
                if (match.ambiguous()) {
                    List<String> options = new ArrayList<>();
                    options.add(MedicineToolText.label(match.best()));
                    match.alternatives().stream().limit(3).map(MedicineToolText::label).forEach(options::add);
                    unresolved.add(new UnresolvedItem(r.query(), r.quantity(), "Several medicines match", options));
                    continue;
                }
                m = match.best();
            }
            int quantity = r.quantity();
            if (r.numberMayBeStrength() && isStrengthNumber(quantity, m.strength())) {
                quantity = 1; // "cetirizine 10" names the 10 mg strength, not ten packs
            }
            medicines.put(m.id(), m);
            quantities.merge(m.id(), quantity, Integer::sum);
        }

        List<PreviewLine> lines = new ArrayList<>();
        Map<Long, Integer> included = new LinkedHashMap<>();
        Map<Long, BigDecimal> prices = new LinkedHashMap<>();
        List<String> blockers = new ArrayList<>();
        BigDecimal subtotal = BigDecimal.ZERO;
        boolean rx = false;
        List<String> outOfStock = new ArrayList<>();
        for (Map.Entry<Long, Integer> e : quantities.entrySet()) {
            MedicineDto m = medicines.get(e.getKey());
            int qty = e.getValue();
            String issue = null;
            if (qty > 50) {
                issue = "At most 50 units of one medicine per order";
            } else if (m.stockQuantity() <= 0) {
                issue = "Out of stock";
                outOfStock.add(m.name());
            } else if (m.stockQuantity() < qty) {
                issue = "Only " + m.stockQuantity() + " left";
            }
            BigDecimal lineTotal = m.price().multiply(BigDecimal.valueOf(qty)).setScale(2, RoundingMode.HALF_UP);
            boolean ok = issue == null;
            lines.add(new PreviewLine(m.id(), m.name(), m.strength(), m.category(), m.price(), qty, lineTotal,
                    m.stockQuantity(), m.stockStatus(), m.prescriptionRequired(), ok, issue));
            if (ok) {
                included.put(m.id(), qty);
                prices.put(m.id(), m.price());
                subtotal = subtotal.add(lineTotal);
                rx |= m.prescriptionRequired();
            } else {
                blockers.add(m.name() + ": " + issue);
            }
        }
        unresolved.forEach(u -> blockers.add("\"" + u.query() + "\": " + u.reason()));

        BigDecimal fee = included.isEmpty() || subtotal.compareTo(OrderService.FREE_DELIVERY_THRESHOLD) >= 0
                ? BigDecimal.ZERO.setScale(2) : OrderService.DELIVERY_FEE;
        BigDecimal total = subtotal.add(fee).setScale(2, RoundingMode.HALF_UP);
        boolean canConfirm = !included.isEmpty();

        String previewId = null;
        Instant expiresAt = null;
        if (canConfirm) {
            previewId = UUID.randomUUID().toString();
            expiresAt = Instant.now().plus(AssistantSessionStore.PREVIEW_TTL);
            session.putPreview(new PendingOrder(previewId, included, prices, source, expiresAt));
        }
        User user = userRepository.findById(principal.getId()).orElse(null);
        DeliveryDefaults delivery = user == null ? new DeliveryDefaults("", "", "")
                : new DeliveryDefaults(user.getFullName(), Objects.toString(user.getAddress(), ""),
                Objects.toString(user.getPhone(), ""));
        int units = included.values().stream().mapToInt(Integer::intValue).sum();
        OrderPreview preview = new OrderPreview(previewId, source, lines, unresolved, units, subtotal.setScale(2),
                fee, total, OrderService.FREE_DELIVERY_THRESHOLD, rx, canConfirm, blockers, delivery, expiresAt);

        List<Notice> notices = new ArrayList<>();
        if (rx) {
            notices.add(new Notice("warning", "RX_REQUIRED", "This order contains prescription medicines. "
                    + "Confirm you hold a valid prescription; the pharmacist verifies it before dispatch."));
        }
        if (!outOfStock.isEmpty()) {
            notices.add(new Notice("warning", "OUT_OF_STOCK", String.join(", ", outOfStock)
                    + (outOfStock.size() == 1 ? " is" : " are") + " out of stock and left out of this order."));
        }
        String reply;
        if (canConfirm) {
            reply = "Here's your order preview: " + units + " unit" + (units == 1 ? "" : "s") + " for "
                    + rupees(total) + (fee.signum() == 0 ? " with free delivery" : " including " + rupees(fee) + " delivery")
                    + ". Check the details and press Confirm to place it." + (blockers.isEmpty() ? ""
                    : " Some items couldn't be added; see the notes on the card.");
        } else {
            reply = "I couldn't prepare an order: " + String.join("; ", blockers) + ".";
        }
        return new ToolOutcome(reply, List.of(new Card("orderPreview", preview)), notices,
                canConfirm ? List.of("Track my latest order") : List.of("Check medicine stock"),
                medicines.size(), unresolved.size());
    }

    private ToolOutcome adminCannotOrder() {
        return new ToolOutcome("Orders are placed from customer accounts. As an admin I can search stock, track any order or run inventory, sales and reconciliation reports.",
                List.of(), List.of(new Notice("info", "FORBIDDEN", "Ordering is available to customer accounts only.")),
                List.of("Run inventory audit", "Track latest order"));
    }

    // ---------- tracking ----------

    private ToolOutcome track(JsonNode a, AppUserPrincipal principal) {
        String tracking = a.path("tracking_number").asText("").trim();
        if (!tracking.isEmpty()) {
            return trackingCard(orderService.track(tracking, principal));
        }
        List<OrderSummaryDto> orders = orderService.list(principal);
        if (orders.isEmpty()) {
            return ToolOutcome.text("There are no orders yet.", defaultSuggestions(principal));
        }
        if (a.path("latest").asBoolean(false)) {
            return trackingCard(orderService.get(orders.get(0).id(), principal));
        }
        List<OrderSummaryDto> recent = orders.stream().limit(5).toList();
        return new ToolOutcome("Here " + (recent.size() == 1 ? "is the most recent order" : "are the " + recent.size() + " most recent orders")
                + ". Ask me to track any of them by tracking number.",
                List.of(new Card("orderList", recent)), List.of(),
                List.of("Track " + recent.get(0).trackingNumber(), principal.isAdmin() ? "Show sales analytics" : "Reorder last prescription"));
    }

    private ToolOutcome trackingCard(OrderDto o) {
        String when = o.status().name().equals("DELIVERED") ? "" : o.estimatedDelivery() == null ? ""
                : " Estimated delivery: " + DAY.format(o.estimatedDelivery()) + ".";
        String reply = "Order " + o.trackingNumber() + " is " + STATUS_LABELS.getOrDefault(o.status().name(), o.status().name())
                + (o.currentLocation() != null ? " (" + o.currentLocation() + ")" : "") + "." + when;
        return new ToolOutcome(reply, List.of(new Card("orderTracking", o)), List.of(), List.of("Show my recent orders"));
    }

    // ---------- admin analytics (native JPA queries) ----------

    private ToolOutcome adminOnly(AppUserPrincipal principal) {
        return new ToolOutcome("Inventory, sales and reconciliation reports are available to pharmacy admins only.", List.of(),
                List.of(new Notice("warning", "FORBIDDEN", "Admin access is required for analytics.")),
                defaultSuggestions(principal));
    }

    private ToolOutcome inventoryAudit(AppUserPrincipal principal) {
        if (!principal.isAdmin()) {
            return adminOnly(principal);
        }
        InventoryReport r = analytics.inventory();
        StringBuilder reply = new StringBuilder().append(r.activeSkus()).append(" active SKUs (")
                .append(r.units()).append(" units) worth ").append(rupees(r.valuation())).append("; ")
                .append(r.lowStock()).append(" low and ").append(r.outOfStock()).append(" out of stock. ");
        List<RestockSuggestion> restock = r.restockSuggestions();
        if (restock.isEmpty()) {
            reply.append("No restock needed right now.");
        } else {
            RestockSuggestion top = restock.get(0);
            reply.append(restock.size()).append(" restock suggestion").append(restock.size() == 1 ? "" : "s")
                    .append("; most urgent: ").append(top.name()).append(" (order ").append(top.recommendedQty()).append(").");
        }
        List<Notice> notices = new ArrayList<>();
        if (r.outOfStock() > 0) {
            notices.add(new Notice("warning", "OUT_OF_STOCK", r.outOfStock() + " SKU(s) are out of stock."));
        }
        return new ToolOutcome(reply.toString(), List.of(new Card("inventoryReport", r)), notices,
                List.of("Show sales analytics", "Run stock reconciliation", "Show LLM metrics & alerts"));
    }

    private ToolOutcome salesAnalytics(AppUserPrincipal principal) {
        if (!principal.isAdmin()) {
            return adminOnly(principal);
        }
        SalesReport r = analytics.sales();
        String reply = r.orders() + " orders, revenue " + rupees(r.revenue()) + " (average " + rupees(r.averageOrderValue())
                + "); " + r.ordersLast30Days() + " in the last 30 days." + (r.topSellers().isEmpty() ? ""
                : " Top seller: " + r.topSellers().get(0).name() + " (" + r.topSellers().get(0).units() + " units).");
        return new ToolOutcome(reply, List.of(new Card("salesReport", r)), List.of(),
                List.of("Run inventory audit", "Run stock reconciliation", "Show LLM metrics & alerts"));
    }

    private ToolOutcome reconciliation(AppUserPrincipal principal) {
        if (!principal.isAdmin()) {
            return adminOnly(principal);
        }
        ReconciliationReport r = analytics.reconcile();
        String scope = "Checked " + r.checked().getOrDefault("orders", 0L) + " orders, "
                + r.checked().getOrDefault("orderItems", 0L) + " items and " + r.checked().getOrDefault("medicines", 0L)
                + " medicines: ";
        List<Notice> notices = new ArrayList<>();
        if (!r.consistent()) {
            notices.add(new Notice("warning", "RECONCILIATION", r.issueCount() + " consistency issue(s) need review."));
        }
        return new ToolOutcome(scope + (r.consistent() ? "no inconsistencies found." : r.issueCount() + " issue(s) found."),
                List.of(new Card("reconciliationReport", r)), notices,
                List.of("Run inventory audit", "Show sales analytics", "Show LLM metrics & alerts"));
    }

    private ToolOutcome llmInsights(AppUserPrincipal principal) {
        if (!principal.isAdmin()) {
            return new ToolOutcome("LLM metrics and alerts are available to pharmacy admins only.", List.of(),
                    List.of(new Notice("warning", "FORBIDDEN", "Admin access is required.")), defaultSuggestions(principal));
        }
        TelemetrySummary s = telemetry.summary();
        StringBuilder reply = new StringBuilder().append(s.recordedCalls()).append(" assistant call")
                .append(s.recordedCalls() == 1 ? "" : "s").append(" recorded across ").append(s.models().size())
                .append(" engine").append(s.models().size() == 1 ? "" : "s").append(". ");
        s.models().stream().filter(m -> !LlmTelemetryService.BUILT_IN.equals(m.model()))
                .max(Comparator.comparingDouble(ModelStats::successRate))
                .ifPresent(m -> reply.append("Most reliable model: ").append(m.label()).append(" (")
                        .append(Math.round(m.successRate() * 100)).append("% success, ").append(Math.round(m.avgLatencyMs()))
                        .append(" ms avg). "));
        reply.append(s.activeAlerts().isEmpty() ? "No active alerts."
                : s.activeAlerts().size() + " active alert" + (s.activeAlerts().size() == 1 ? "" : "s") + ".");
        List<Notice> notices = s.activeAlerts().stream().limit(3)
                .map(a -> new Notice("critical".equals(a.severity()) ? "danger" : "warning", a.type(), a.message()))
                .toList();
        return new ToolOutcome(reply.toString(), List.of(new Card("llmInsights", s)), notices,
                List.of("Run inventory audit", "Show sales analytics", "Run stock reconciliation"));
    }

    // ---------- formatting ----------

    public static String rupees(BigDecimal amount) {
        NumberFormat f = NumberFormat.getCurrencyInstance(Locale.of("en", "IN"));
        return f.format(amount == null ? BigDecimal.ZERO : amount);
    }

    /** Short display label for a medicine. */
    static final class MedicineToolText {
        private MedicineToolText() {
        }

        static String label(MedicineDto m) {
            return m.name() + (m.strength() != null ? " " + m.strength() : "");
        }
    }
}
