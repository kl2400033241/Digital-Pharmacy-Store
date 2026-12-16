package com.zingzing.pharmacy.service.analytics;

import com.zingzing.pharmacy.dto.AnalyticsDtos.*;
import com.zingzing.pharmacy.model.Medicine;
import com.zingzing.pharmacy.model.OrderStatus;
import com.zingzing.pharmacy.model.PaymentStatus;
import com.zingzing.pharmacy.repository.MedicineRepository;
import jakarta.persistence.EntityManager;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.Instant;
import java.util.*;

/**
 * Admin analytics computed in-process with aggregate JPA queries, so inventory
 * valuation, restock suggestions, sales analytics and stock reconciliation need
 * no external worker processes. Every report is read in one read-only
 * transaction, giving a consistent snapshot of the catalog and orders.
 */
@Service
public class PharmacyAnalyticsService {

    static final int LEAD_TIME_DAYS = 7;       // supplier lead time used by the restock model
    static final int COVER_DAYS = 21;          // stock to hold after a restock arrives
    static final int DEMAND_WINDOW_DAYS = 30;
    private static final int TOP_SELLERS = 10;
    private static final int MAX_ISSUES = 100;
    private static final int MAX_UNITS_PER_LINE = 50;
    private static final List<OrderStatus> MILESTONES = List.of(OrderStatus.values());

    private final EntityManager em;
    private final MedicineRepository medicineRepository;

    public PharmacyAnalyticsService(EntityManager em, MedicineRepository medicineRepository) {
        this.em = em;
        this.medicineRepository = medicineRepository;
    }

    // ---------- inventory valuation and restock suggestions ----------

    @Transactional(readOnly = true)
    public InventoryReport inventory() {
        long t0 = System.nanoTime();
        Instant now = Instant.now();
        Instant since = now.minus(Duration.ofDays(DEMAND_WINDOW_DAYS));

        Map<Long, Long> unitsTotal = new HashMap<>();
        Map<Long, Instant> firstSale = new HashMap<>();
        for (Object[] row : em.createQuery("select oi.medicine.id, sum(oi.quantity), min(o.placedAt) "
                + "from OrderItem oi join oi.order o group by oi.medicine.id", Object[].class).getResultList()) {
            unitsTotal.put((Long) row[0], ((Number) row[1]).longValue());
            firstSale.put((Long) row[0], (Instant) row[2]);
        }
        Map<Long, Long> unitsWindow = new HashMap<>();
        for (Object[] row : em.createQuery("select oi.medicine.id, sum(oi.quantity) from OrderItem oi join oi.order o "
                        + "where o.placedAt >= :since group by oi.medicine.id", Object[].class)
                .setParameter("since", since).getResultList()) {
            unitsWindow.put((Long) row[0], ((Number) row[1]).longValue());
        }

        int skus = 0, active = 0, inStock = 0, low = 0, out = 0, rx = 0;
        long units = 0;
        BigDecimal valuation = BigDecimal.ZERO;
        Map<String, long[]> catCounts = new TreeMap<>();
        Map<String, BigDecimal> catValue = new HashMap<>();
        List<RestockSuggestion> restock = new ArrayList<>();

        for (Medicine m : medicineRepository.findAll()) {
            skus++;
            if (!m.isActive()) {
                continue;
            }
            active++;
            int stock = m.getStockQuantity();
            BigDecimal value = m.getPrice().multiply(BigDecimal.valueOf(stock));
            units += stock;
            valuation = valuation.add(value);
            rx += m.isPrescriptionRequired() ? 1 : 0;
            long[] c = catCounts.computeIfAbsent(m.getCategory(), k -> new long[2]);
            c[0]++;
            c[1] += stock;
            catValue.merge(m.getCategory(), value, BigDecimal::add);

            String status = stockStatus(stock, m.getReorderLevel());
            switch (status) {
                case "OUT_OF_STOCK" -> out++;
                case "LOW_STOCK" -> low++;
                default -> inStock++;
            }

            double daily = dailyDemand(unitsWindow.get(m.getId()), unitsTotal.get(m.getId()),
                    firstSale.get(m.getId()), now);
            Double cover = daily > 0 ? stock / daily : null;
            boolean needs = !status.equals("IN_STOCK") || (cover != null && cover < LEAD_TIME_DAYS);
            if (needs) {
                int target = (int) Math.ceil(daily * (LEAD_TIME_DAYS + COVER_DAYS)) + m.getReorderLevel();
                int qty = Math.max(Math.max(target - stock, m.getReorderLevel() * 2 - stock), 1);
                restock.add(new RestockSuggestion(m.getId(), label(m), m.getCategory(), stock, m.getReorderLevel(),
                        status, round(daily, 2), cover == null ? null : round(cover, 1), qty,
                        m.isPrescriptionRequired()));
            }
        }
        restock.sort(Comparator.comparingInt((RestockSuggestion r) -> statusRank(r.status()))
                .thenComparingDouble(r -> r.daysOfCover() == null ? Double.MAX_VALUE : r.daysOfCover())
                .thenComparing(RestockSuggestion::name));

        List<CategoryValuation> categories = new ArrayList<>();
        catCounts.forEach((name, c) -> categories.add(new CategoryValuation(name, (int) c[0], c[1], money(catValue.get(name)))));
        categories.sort(Comparator.comparing(CategoryValuation::valuation).reversed());

        return new InventoryReport(skus, active, units, money(valuation), inStock, low, out, rx, categories, restock,
                new ForecastModel(LEAD_TIME_DAYS, COVER_DAYS, DEMAND_WINDOW_DAYS), elapsed(t0), now);
    }

    /** Daily demand: the recent window when it has sales, else the lifetime average since the first sale. */
    static double dailyDemand(Long unitsWindow, Long unitsTotal, Instant firstSale, Instant now) {
        if (unitsWindow != null && unitsWindow > 0) {
            return unitsWindow / (double) DEMAND_WINDOW_DAYS;
        }
        if (unitsTotal != null && unitsTotal > 0 && firstSale != null) {
            double days = Math.max(1.0, Duration.between(firstSale, now).toSeconds() / 86400.0);
            return unitsTotal / days;
        }
        return 0.0;
    }

    // ---------- orders and revenue ----------

    @Transactional(readOnly = true)
    public SalesReport sales() {
        long t0 = System.nanoTime();
        Instant now = Instant.now();
        long orders = 0;
        BigDecimal revenue = BigDecimal.ZERO;
        Map<String, Object[]> byStatus = new LinkedHashMap<>();
        Map<String, Object[]> byPayStatus = new LinkedHashMap<>();
        Map<String, Object[]> byMethod = new LinkedHashMap<>();
        for (Object[] row : em.createQuery("select o.status, o.paymentStatus, o.paymentMethod, count(o), "
                + "coalesce(sum(o.totalAmount), 0) from Order o group by o.status, o.paymentStatus, o.paymentMethod",
                Object[].class).getResultList()) {
            long n = ((Number) row[3]).longValue();
            BigDecimal amount = toDecimal(row[4]);
            orders += n;
            revenue = revenue.add(amount);
            addBucket(byStatus, String.valueOf(row[0]), n, amount);
            addBucket(byPayStatus, String.valueOf(row[1]), n, amount);
            addBucket(byMethod, String.valueOf(row[2]), n, amount);
        }

        Object[] recent = em.createQuery("select count(o), coalesce(sum(o.totalAmount), 0) from Order o "
                        + "where o.placedAt >= :since", Object[].class)
                .setParameter("since", now.minus(Duration.ofDays(30))).getSingleResult();

        List<TopSeller> sellers = new ArrayList<>();
        for (Object[] row : em.createQuery("select oi.medicine.id, max(oi.medicineName), sum(oi.quantity), "
                + "sum(oi.lineTotal), count(distinct o.id) from OrderItem oi join oi.order o group by oi.medicine.id",
                Object[].class).getResultList()) {
            sellers.add(new TopSeller((Long) row[0], (String) row[1], ((Number) row[2]).longValue(),
                    money(toDecimal(row[3])), ((Number) row[4]).longValue()));
        }
        sellers.sort(Comparator.comparingLong(TopSeller::units).reversed()
                .thenComparing(TopSeller::revenue, Comparator.reverseOrder()));

        return new SalesReport(orders, money(revenue),
                orders == 0 ? money(BigDecimal.ZERO) : revenue.divide(BigDecimal.valueOf(orders), 2, RoundingMode.HALF_UP),
                ((Number) recent[0]).longValue(), money(toDecimal(recent[1])),
                buckets(byStatus), buckets(byPayStatus), buckets(byMethod),
                sellers.stream().limit(TOP_SELLERS).toList(), fulfilment(), elapsed(t0), now);
    }

    /** Hours from placement to the first time each milestone was reached. */
    private List<Fulfilment> fulfilment() {
        Map<Long, Instant> placed = new HashMap<>();
        for (Object[] row : em.createQuery("select o.id, o.placedAt from Order o", Object[].class).getResultList()) {
            placed.put((Long) row[0], (Instant) row[1]);
        }
        Map<OrderStatus, List<Double>> hours = new EnumMap<>(OrderStatus.class);
        for (Object[] row : em.createQuery("select h.order.id, h.status, min(h.changedAt) from OrderStatusHistory h "
                + "group by h.order.id, h.status", Object[].class).getResultList()) {
            OrderStatus status = (OrderStatus) row[1];
            Instant at = placed.get((Long) row[0]);
            if (status == OrderStatus.PLACED || at == null) {
                continue;
            }
            hours.computeIfAbsent(status, k -> new ArrayList<>())
                    .add(Duration.between(at, (Instant) row[2]).toSeconds() / 3600.0);
        }
        List<Fulfilment> result = new ArrayList<>();
        for (OrderStatus m : MILESTONES) {
            List<Double> h = hours.get(m);
            if (h != null && !h.isEmpty()) {
                DoubleSummaryStatistics s = h.stream().mapToDouble(Double::doubleValue).summaryStatistics();
                result.add(new Fulfilment(m.name(), s.getCount(), round(s.getAverage(), 1), round(s.getMin(), 1),
                        round(s.getMax(), 1)));
            }
        }
        return result;
    }

    // ---------- stock and order reconciliation ----------

    @Transactional(readOnly = true)
    public ReconciliationReport reconcile() {
        long t0 = System.nanoTime();
        List<Issue> issues = new ArrayList<>();
        Map<String, Long> checked = new LinkedHashMap<>();
        Map<Long, BigDecimal> itemSums = new HashMap<>();
        Map<Long, Integer> itemCounts = new HashMap<>();
        Map<Long, Long> openUnits = new HashMap<>();

        List<Object[]> items = em.createQuery("select oi.id, o.id, o.trackingNumber, oi.quantity, oi.unitPrice, "
                + "oi.lineTotal, m.id, o.status from OrderItem oi join oi.order o left join oi.medicine m", Object[].class)
                .getResultList();
        for (Object[] row : items) {
            Long itemId = (Long) row[0];
            Long orderId = (Long) row[1];
            String tracking = (String) row[2];
            int qty = ((Number) row[3]).intValue();
            BigDecimal unit = toDecimal(row[4]);
            BigDecimal line = toDecimal(row[5]);
            if (qty <= 0 || qty > MAX_UNITS_PER_LINE) {
                issues.add(new Issue("ITEM_QUANTITY", tracking, "item " + itemId + " has quantity " + qty + " (allowed 1-50)"));
            }
            if (unit.multiply(BigDecimal.valueOf(qty)).setScale(2, RoundingMode.HALF_UP).compareTo(line) != 0) {
                issues.add(new Issue("LINE_TOTAL", tracking, "item " + itemId + ": " + unit + " x " + qty + " != " + line));
            }
            if (row[6] == null) {
                issues.add(new Issue("ITEM_MEDICINE", tracking, "item " + itemId + " references a missing medicine"));
            } else if (row[7] != OrderStatus.DELIVERED) {
                openUnits.merge((Long) row[6], (long) qty, Long::sum);
            }
            itemSums.merge(orderId, line, BigDecimal::add);
            itemCounts.merge(orderId, 1, Integer::sum);
        }
        checked.put("orderItems", (long) items.size());

        Map<Long, List<OrderStatus>> history = new HashMap<>();
        List<Object[]> historyRows = em.createQuery("select h.order.id, h.status from OrderStatusHistory h "
                + "order by h.order.id, h.changedAt, h.id", Object[].class).getResultList();
        for (Object[] row : historyRows) {
            history.computeIfAbsent((Long) row[0], k -> new ArrayList<>()).add((OrderStatus) row[1]);
        }
        checked.put("historyEntries", (long) historyRows.size());

        List<Object[]> orders = em.createQuery("select o.id, o.trackingNumber, o.status, o.paymentStatus, o.subtotal, "
                + "o.deliveryFee, o.totalAmount from Order o", Object[].class).getResultList();
        for (Object[] row : orders) {
            Long id = (Long) row[0];
            String tracking = (String) row[1];
            OrderStatus status = (OrderStatus) row[2];
            BigDecimal subtotal = toDecimal(row[4]);
            BigDecimal fee = toDecimal(row[5]);
            BigDecimal total = toDecimal(row[6]);
            BigDecimal sum = itemSums.getOrDefault(id, BigDecimal.ZERO);
            if (itemCounts.getOrDefault(id, 0) == 0) {
                issues.add(new Issue("EMPTY_ORDER", tracking, "order has no items"));
            }
            if (subtotal.compareTo(sum) != 0) {
                issues.add(new Issue("SUBTOTAL", tracking, "subtotal " + subtotal + " != sum of items " + sum));
            }
            if (subtotal.add(fee).compareTo(total) != 0) {
                issues.add(new Issue("TOTAL", tracking, subtotal + " + " + fee + " != total " + total));
            }
            List<OrderStatus> steps = history.getOrDefault(id, List.of());
            if (steps.isEmpty()) {
                issues.add(new Issue("NO_HISTORY", tracking, "order has no status history"));
                continue;
            }
            if (steps.get(0) != OrderStatus.PLACED) {
                issues.add(new Issue("HISTORY_START", tracking, "first history entry is " + steps.get(0) + ", expected PLACED"));
            }
            for (int i = 1; i < steps.size(); i++) {
                if (steps.get(i).ordinal() < steps.get(i - 1).ordinal()) {
                    issues.add(new Issue("HISTORY_ORDER", tracking, "status history moves backwards: " + steps));
                    break;
                }
            }
            if (steps.get(steps.size() - 1) != status) {
                issues.add(new Issue("STATUS_MISMATCH", tracking, "order status " + status
                        + " but latest history entry is " + steps.get(steps.size() - 1)));
            }
            if (status == OrderStatus.DELIVERED && row[3] == PaymentStatus.PENDING) {
                issues.add(new Issue("PAYMENT_OPEN", tracking, "delivered order still has payment PENDING"));
            }
        }
        checked.put("orders", (long) orders.size());

        List<Commitment> committed = new ArrayList<>();
        List<Medicine> medicines = medicineRepository.findAll();
        for (Medicine m : medicines) {
            long open = openUnits.getOrDefault(m.getId(), 0L);
            if (m.getStockQuantity() < 0) {
                issues.add(new Issue("NEGATIVE_STOCK", m.getName(), "medicine " + m.getId() + " has stock " + m.getStockQuantity()));
            }
            if (!m.isActive() && open > 0) {
                issues.add(new Issue("INACTIVE_IN_PIPELINE", m.getName(), open + " units in undelivered orders for a hidden medicine"));
            }
            if (open > 0) {
                committed.add(new Commitment(m.getId(), label(m), open, m.getStockQuantity()));
            }
        }
        checked.put("medicines", (long) medicines.size());
        committed.sort(Comparator.comparingLong(Commitment::openOrderUnits).reversed());

        Map<String, Long> byCheck = new TreeMap<>();
        issues.forEach(i -> byCheck.merge(i.check(), 1L, Long::sum));
        return new ReconciliationReport(checked, issues.size(), byCheck, issues.stream().limit(MAX_ISSUES).toList(),
                issues.isEmpty(), committed.stream().limit(15).toList(), elapsed(t0), Instant.now());
    }

    // ---------- helpers ----------

    static String stockStatus(int stock, int reorderLevel) {
        return stock <= 0 ? "OUT_OF_STOCK" : stock <= reorderLevel ? "LOW_STOCK" : "IN_STOCK";
    }

    private static int statusRank(String status) {
        return switch (status) {
            case "OUT_OF_STOCK" -> 0;
            case "LOW_STOCK" -> 1;
            default -> 2;
        };
    }

    private static String label(Medicine m) {
        return m.getName() + (m.getStrength() != null ? " " + m.getStrength() : "");
    }

    private static void addBucket(Map<String, Object[]> map, String key, long n, BigDecimal amount) {
        Object[] b = map.computeIfAbsent(key, k -> new Object[]{0L, BigDecimal.ZERO});
        b[0] = (Long) b[0] + n;
        b[1] = ((BigDecimal) b[1]).add(amount);
    }

    private static List<Bucket> buckets(Map<String, Object[]> map) {
        return map.entrySet().stream()
                .map(e -> new Bucket(e.getKey(), (Long) e.getValue()[0], money((BigDecimal) e.getValue()[1])))
                .sorted(Comparator.comparingLong(Bucket::orders).reversed().thenComparing(Bucket::key))
                .toList();
    }

    private static BigDecimal toDecimal(Object value) {
        if (value == null) {
            return BigDecimal.ZERO;
        }
        return value instanceof BigDecimal b ? b : new BigDecimal(value.toString());
    }

    private static BigDecimal money(BigDecimal v) {
        return (v == null ? BigDecimal.ZERO : v).setScale(2, RoundingMode.HALF_UP);
    }

    private static double round(double v, int places) {
        double f = Math.pow(10, places);
        return Math.round(v * f) / f;
    }

    private static long elapsed(long t0) {
        return (System.nanoTime() - t0) / 1_000_000;
    }
}
