package com.zingzing.pharmacy.service.assistant;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.zingzing.pharmacy.dto.AssistantDtos.*;
import com.zingzing.pharmacy.dto.MedicineDtos.MedicineDto;
import com.zingzing.pharmacy.dto.MpiDtos.MpiJob;
import com.zingzing.pharmacy.dto.MpiDtos.MpiRunDto;
import com.zingzing.pharmacy.dto.OrderDtos.OrderDto;
import com.zingzing.pharmacy.dto.OrderDtos.OrderItemDto;
import com.zingzing.pharmacy.dto.OrderSummaryDto;
import com.zingzing.pharmacy.exception.ApiException;
import com.zingzing.pharmacy.model.User;
import com.zingzing.pharmacy.repository.UserRepository;
import com.zingzing.pharmacy.security.AppUserPrincipal;
import com.zingzing.pharmacy.service.MedicineService;
import com.zingzing.pharmacy.service.MpiBatchService;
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

    public record ToolOutcome(String reply, List<Card> cards, List<Notice> notices, List<String> suggestions) {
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
    private final MpiBatchService mpiBatchService;
    private final ObjectMapper mapper;
    private final ArrayNode userTools;
    private final ArrayNode adminTools;

    public AssistantToolExecutor(MedicineMatcher matcher, MedicineService medicineService, OrderService orderService,
                                 UserRepository userRepository, MpiBatchService mpiBatchService, ObjectMapper mapper) {
        this.matcher = matcher;
        this.medicineService = medicineService;
        this.orderService = orderService;
        this.userRepository = userRepository;
        this.mpiBatchService = mpiBatchService;
        this.mapper = mapper;
        this.userTools = declarations(SEARCH, PREVIEW, TRACK, REORDER);
        this.adminTools = declarations(SEARCH, TRACK, ANALYTICS);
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
    private static final String ANALYTICS = """
            {"name":"run_batch_analytics","description":"Run the parallel MPI database job: inventory (stock health, low stock, reorder forecast), analytics (orders, revenue, top sellers, turnaround), reconcile (consistency checks) or all.",
             "parameters":{"type":"OBJECT","properties":{"job":{"type":"STRING","enum":["inventory","analytics","reconcile","all"]}},"required":["job"]}}""";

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
                case "run_batch_analytics" -> analytics(a, principal);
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
                ? "I can check medicine stock, track any order and run the parallel MPI inventory, sales and reconciliation jobs. What would you like?"
                : "I can check medicine availability and prices, prepare an order for you to confirm, track your orders and reorder your last order. What would you like?";
        return ToolOutcome.text(reply, defaultSuggestions(principal));
    }

    public List<String> defaultSuggestions(AppUserPrincipal principal) {
        return principal.isAdmin()
                ? List.of("Run MPI inventory audit", "Show sales analytics", "Check low stock forecast", "Track latest order")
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
                    List.of("Check medicine stock", "Show pain relief medicines"));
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
        suggestions.add(principal.isAdmin() ? "Run MPI inventory audit" : "Track my latest order");
        return new ToolOutcome(reply, List.of(new Card("medicines", found)), notices, suggestions);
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
                canConfirm ? List.of("Track my latest order") : List.of("Check medicine stock"));
    }

    private ToolOutcome adminCannotOrder() {
        return new ToolOutcome("Orders are placed from customer accounts. As an admin I can search stock, track any order or run the MPI batch analytics.",
                List.of(), List.of(new Notice("info", "FORBIDDEN", "Ordering is available to customer accounts only.")),
                List.of("Run MPI inventory audit", "Track latest order"));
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

    // ---------- MPI analytics (admin) ----------

    private ToolOutcome analytics(JsonNode a, AppUserPrincipal principal) {
        if (!principal.isAdmin()) {
            return new ToolOutcome("Batch analytics are available to pharmacy admins only.", List.of(),
                    List.of(new Notice("warning", "FORBIDDEN", "Admin access is required for MPI batch jobs.")),
                    defaultSuggestions(principal));
        }
        MpiJob job = MpiJob.parse(a.path("job").asText("all"));
        MpiRunDto run = mpiBatchService.run(job, null, principal.getUsername());
        List<Notice> notices = new ArrayList<>();
        if (!run.ok()) {
            String err = run.error() != null ? run.error() : "One or more ranks failed; see the rank telemetry.";
            notices.add(new Notice("danger", "MPI_FAILED", err));
            return new ToolOutcome("The MPI batch job did not complete: " + err, List.of(new Card("mpiReport", run)),
                    notices, List.of("Run MPI inventory audit"));
        }
        StringBuilder reply = new StringBuilder("Done: ").append(run.ranks()).append(" MPI ranks processed the job in ")
                .append(Math.round(run.workerElapsedMs() == null ? run.wallTimeMs() : run.workerElapsedMs())).append(" ms. ");
        JsonNode results = run.results();
        JsonNode inv = results.path("inventory");
        if (!inv.isMissingNode()) {
            reply.append(inv.path("activeSkus").asInt()).append(" active SKUs worth ")
                    .append(rupees(new BigDecimal(inv.path("valuation").asText("0")))).append("; ")
                    .append(inv.path("lowStock").asInt()).append(" low and ").append(inv.path("outOfStock").asInt())
                    .append(" out of stock, ").append(inv.path("reorderRecommendations").size()).append(" reorder suggestion(s). ");
            if (inv.path("outOfStock").asInt() > 0) {
                notices.add(new Notice("warning", "OUT_OF_STOCK", inv.path("outOfStock").asInt() + " SKU(s) are out of stock."));
            }
        }
        JsonNode an = results.path("analytics");
        if (!an.isMissingNode()) {
            reply.append(an.path("orders").asInt()).append(" orders, revenue ")
                    .append(rupees(new BigDecimal(an.path("revenue").asText("0")))).append(". ");
        }
        JsonNode rec = results.path("reconciliation");
        if (!rec.isMissingNode()) {
            int issues = rec.path("issueCount").asInt();
            reply.append(issues == 0 ? "Reconciliation found no inconsistencies." : "Reconciliation found " + issues + " issue(s).");
            if (issues > 0) {
                notices.add(new Notice("warning", "RECONCILIATION", issues + " consistency issue(s) need review."));
            }
        }
        return new ToolOutcome(reply.toString().trim(), List.of(new Card("mpiReport", run)), notices,
                List.of("Show sales analytics", "Run stock reconciliation", "Check low stock forecast"));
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
