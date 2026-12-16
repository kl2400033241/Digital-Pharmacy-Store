package com.zingzing.pharmacy.service;

import com.zingzing.pharmacy.service.prescription.PrescriptionStore;
import io.micrometer.core.instrument.MeterRegistry;
import com.zingzing.pharmacy.dto.OrderDtos.*;
import com.zingzing.pharmacy.dto.OrderSummaryDto;
import com.zingzing.pharmacy.exception.ApiException;
import com.zingzing.pharmacy.model.*;
import com.zingzing.pharmacy.repository.MedicineRepository;
import com.zingzing.pharmacy.repository.OrderRepository;
import com.zingzing.pharmacy.repository.UserRepository;
import com.zingzing.pharmacy.security.AppUserPrincipal;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.security.SecureRandom;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

@Service
public class OrderService {

    public static final BigDecimal FREE_DELIVERY_THRESHOLD = new BigDecimal("499.00");
    public static final BigDecimal DELIVERY_FEE = new BigDecimal("40.00");
    private static final int MAX_UNITS_PER_MEDICINE = 50;

    private static final Pattern UPI_ID = Pattern.compile("^[a-zA-Z0-9._-]{2,64}@[a-zA-Z][a-zA-Z0-9]{1,63}$");
    private static final String ALPHANUM = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";
    private static final DateTimeFormatter TRACKING_DATE = DateTimeFormatter.ofPattern("yyMMdd").withZone(ZoneOffset.UTC);
    private static final SecureRandom RANDOM = new SecureRandom();

    private static final Map<OrderStatus, String> DEFAULT_NOTES = Map.of(
            OrderStatus.PLACED, "Order placed successfully.",
            OrderStatus.VERIFIED, "Order verified by the pharmacist.",
            OrderStatus.PACKED, "Medicines packed and sealed for dispatch.",
            OrderStatus.OUT_FOR_DELIVERY, "Order handed to the delivery partner.",
            OrderStatus.DELIVERED, "Order delivered. Get well soon!");

    private static final Map<OrderStatus, String> DEFAULT_LOCATIONS = Map.of(
            OrderStatus.PLACED, "Zing Zing Pharmacy order desk",
            OrderStatus.VERIFIED, "Zing Zing Pharmacy verification desk",
            OrderStatus.PACKED, "Zing Zing Pharmacy dispatch hub",
            OrderStatus.OUT_FOR_DELIVERY, "With delivery partner",
            OrderStatus.DELIVERED, "Delivered to customer");

    private final OrderRepository orderRepository;
    private final MedicineRepository medicineRepository;
    private final UserRepository userRepository;
    private final PrescriptionStore prescriptions;
    private final MeterRegistry meters;

    public OrderService(OrderRepository orderRepository, MedicineRepository medicineRepository,
                        UserRepository userRepository, PrescriptionStore prescriptions, MeterRegistry meters) {
        this.orderRepository = orderRepository;
        this.medicineRepository = medicineRepository;
        this.userRepository = userRepository;
        this.prescriptions = prescriptions;
        this.meters = meters;
    }

    /**
     * Places an order atomically: validates the cart and payment, locks the
     * medicine rows, checks and decrements stock, and stores the order, its items
     * and the first tracking milestone. Any failure rolls everything back.
     */
    @Transactional
    public OrderDto placeOrder(PlaceOrderRequest request, AppUserPrincipal principal) {
        User user = userRepository.findById(principal.getId())
                .orElseThrow(() -> ApiException.notFound("Account not found"));

        // Merge duplicate lines for the same medicine, keeping cart order.
        Map<Long, Integer> quantities = new LinkedHashMap<>();
        for (OrderItemRequest item : request.items()) {
            quantities.merge(item.medicineId(), item.quantity(), Integer::sum);
        }
        quantities.forEach((id, qty) -> {
            if (qty > MAX_UNITS_PER_MEDICINE) {
                throw ApiException.badRequest("At most " + MAX_UNITS_PER_MEDICINE + " units of one medicine per order.");
            }
        });

        // An uploaded prescription must belong to this customer and still be valid.
        String prescriptionReference = request.prescriptionReference() == null || request.prescriptionReference().isBlank()
                ? null : prescriptions.require(request.prescriptionReference(), user.getId()).reference();

        PaymentOutcome payment = processPayment(request.payment());

        Map<Long, Medicine> medicines = medicineRepository.findAllByIdForUpdate(quantities.keySet()).stream()
                .collect(Collectors.toMap(Medicine::getId, Function.identity()));

        List<String> problems = new ArrayList<>();
        for (Map.Entry<Long, Integer> line : quantities.entrySet()) {
            Medicine m = medicines.get(line.getKey());
            if (m == null || !m.isActive()) {
                problems.add("Medicine #" + line.getKey() + " is no longer available");
            } else if (m.getStockQuantity() < line.getValue()) {
                problems.add(m.getStockQuantity() == 0
                        ? m.getName() + " is out of stock"
                        : m.getName() + ": only " + m.getStockQuantity() + " left (requested " + line.getValue() + ")");
            }
        }
        if (!problems.isEmpty()) {
            throw ApiException.conflict("Insufficient stock. " + String.join("; ", problems) + ".");
        }

        Order order = new Order();
        order.setUser(user);
        order.setTrackingNumber(generateTrackingNumber());
        order.setRecipientName(request.recipientName().trim());
        order.setDeliveryAddress(request.deliveryAddress().trim());
        order.setContactPhone(request.contactPhone().trim());
        order.setPrescriptionReference(prescriptionReference);

        BigDecimal subtotal = BigDecimal.ZERO;
        for (Map.Entry<Long, Integer> line : quantities.entrySet()) {
            Medicine m = medicines.get(line.getKey());
            int qty = line.getValue();
            m.setStockQuantity(m.getStockQuantity() - qty); // real-time stock reduction

            OrderItem item = new OrderItem();
            item.setMedicine(m);
            item.setMedicineName(m.getName() + (m.getStrength() != null ? " " + m.getStrength() : ""));
            item.setUnitPrice(m.getPrice());
            item.setQuantity(qty);
            item.setLineTotal(m.getPrice().multiply(BigDecimal.valueOf(qty)).setScale(2, RoundingMode.HALF_UP));
            order.addItem(item);
            subtotal = subtotal.add(item.getLineTotal());
        }
        BigDecimal fee = subtotal.compareTo(FREE_DELIVERY_THRESHOLD) >= 0 ? BigDecimal.ZERO.setScale(2) : DELIVERY_FEE;
        order.setSubtotal(subtotal.setScale(2, RoundingMode.HALF_UP));
        order.setDeliveryFee(fee);
        order.setTotalAmount(subtotal.add(fee).setScale(2, RoundingMode.HALF_UP));

        Instant now = Instant.now();
        order.setPlacedAt(now);
        order.setPaymentMethod(request.payment().method());
        order.setPaymentStatus(payment.status());
        order.setPaymentReference(payment.reference());
        order.setPaymentDetail(payment.detail());
        order.setPaidAt(payment.status() == PaymentStatus.PAID ? now : null);
        order.setStatus(OrderStatus.PLACED);
        order.setCurrentLocation(DEFAULT_LOCATIONS.get(OrderStatus.PLACED));
        order.setEstimatedDelivery(now.plus(3, ChronoUnit.DAYS));
        order.addHistory(new OrderStatusHistory(OrderStatus.PLACED,
                payment.status() == PaymentStatus.PAID
                        ? "Order placed. Payment received via " + label(request.payment().method()) + "."
                        : "Order placed. Payment will be collected on delivery.",
                DEFAULT_LOCATIONS.get(OrderStatus.PLACED), user.getEmail(), now));

        OrderDto saved = OrderDto.from(orderRepository.save(order));
        meters.counter("pharmacy.orders.created", "payment", request.payment().method().name(),
                "prescription", prescriptionReference == null ? "none" : "attached").increment();
        return saved;
    }

    @Transactional(readOnly = true)
    public List<OrderSummaryDto> list(AppUserPrincipal principal) {
        List<Order> orders = principal.isAdmin()
                ? orderRepository.findAllByOrderByPlacedAtDesc()
                : orderRepository.findByUserIdOrderByPlacedAtDesc(principal.getId());
        return orders.stream().map(OrderSummaryDto::from).toList();
    }

    @Transactional(readOnly = true)
    public OrderDto get(Long id, AppUserPrincipal principal) {
        return OrderDto.from(authorize(orderRepository.findById(id), principal));
    }

    @Transactional(readOnly = true)
    public OrderDto track(String trackingNumber, AppUserPrincipal principal) {
        String normalized = trackingNumber == null ? "" : trackingNumber.trim();
        if (normalized.isEmpty() || normalized.length() > 32) {
            throw ApiException.badRequest("Enter a valid tracking number.");
        }
        return OrderDto.from(authorize(orderRepository.findByTrackingNumberIgnoreCase(normalized), principal));
    }

    /**
     * Moves an order forward along the milestones. Skipped milestones are recorded
     * too, so the tracking history always shows a complete timeline.
     */
    @Transactional
    public OrderDto updateStatus(Long id, UpdateStatusRequest request, AppUserPrincipal admin) {
        Order order = orderRepository.findById(id).orElseThrow(() -> ApiException.notFound("Order not found"));
        OrderStatus current = order.getStatus();
        OrderStatus target = request.status();
        if (current == OrderStatus.DELIVERED) {
            throw ApiException.conflict("This order has already been delivered.");
        }
        if (!target.isAfter(current)) {
            throw ApiException.badRequest("Order is already " + current + ". Status can only move forward.");
        }

        Instant now = Instant.now();
        for (OrderStatus step : OrderStatus.values()) {
            if (!step.isAfter(current) || step.isAfter(target)) {
                continue;
            }
            boolean isTarget = step == target;
            String note = isTarget && request.note() != null && !request.note().isBlank()
                    ? request.note().trim() : DEFAULT_NOTES.get(step);
            String location = isTarget && request.location() != null && !request.location().isBlank()
                    ? request.location().trim() : DEFAULT_LOCATIONS.get(step);
            order.addHistory(new OrderStatusHistory(step, note, location, admin.getUsername(), now));
            order.setCurrentLocation(location);
        }
        order.setStatus(target);

        if (target == OrderStatus.DELIVERED) {
            order.setEstimatedDelivery(now);
            if (order.getPaymentStatus() == PaymentStatus.PENDING) {
                order.setPaymentStatus(PaymentStatus.PAID); // cash collected on delivery
                order.setPaidAt(now);
            }
        }
        return OrderDto.from(orderRepository.saveAndFlush(order));
    }

    @Transactional(readOnly = true)
    public DashboardDto dashboard(long medicineCount, long lowStock, long users) {
        long total = orderRepository.count();
        long delivered = orderRepository.countByStatus(OrderStatus.DELIVERED);
        return new DashboardDto(total, total - delivered, delivered, orderRepository.sumTotal(),
                medicineCount, lowStock, users);
    }

    private Order authorize(Optional<Order> maybeOrder, AppUserPrincipal principal) {
        Order order = maybeOrder.orElseThrow(() -> ApiException.notFound("Order not found"));
        if (!principal.isAdmin() && !order.getUser().getId().equals(principal.getId())) {
            // Same response as a missing order, so tracking numbers can't be probed.
            throw ApiException.notFound("Order not found");
        }
        return order;
    }

    private record PaymentOutcome(PaymentStatus status, String reference, String detail) {
    }

    /** Simulated payment step: validates the method-specific details and issues a reference. */
    private PaymentOutcome processPayment(PaymentRequest payment) {
        String reference = "PAY-" + payment.method().name() + "-" + randomCode(10);
        return switch (payment.method()) {
            case UPI -> {
                String upi = payment.upiId() == null ? "" : payment.upiId().trim();
                if (!UPI_ID.matcher(upi).matches()) {
                    throw ApiException.badRequest("Enter a valid UPI ID, for example name@bank.");
                }
                yield new PaymentOutcome(PaymentStatus.PAID, reference, maskUpi(upi));
            }
            case CARD -> {
                if (payment.cardHolderName() == null || payment.cardHolderName().isBlank()) {
                    throw ApiException.badRequest("Card holder name is required.");
                }
                if (payment.cardLast4() == null || !payment.cardLast4().matches("\\d{4}")) {
                    throw ApiException.badRequest("Card details are incomplete.");
                }
                String brand = payment.cardBrand() == null || payment.cardBrand().isBlank()
                        ? "CARD" : payment.cardBrand().trim().toUpperCase(Locale.ROOT);
                yield new PaymentOutcome(PaymentStatus.PAID, reference, brand + " •••• " + payment.cardLast4());
            }
            case COD -> new PaymentOutcome(PaymentStatus.PENDING, reference, "Pay on delivery");
        };
    }

    private String generateTrackingNumber() {
        for (int attempt = 0; attempt < 10; attempt++) {
            String candidate = "ZZP" + TRACKING_DATE.format(Instant.now()) + randomCode(6);
            if (!orderRepository.existsByTrackingNumber(candidate)) {
                return candidate;
            }
        }
        throw new IllegalStateException("Could not generate a unique tracking number");
    }

    static String randomCode(int length) {
        StringBuilder sb = new StringBuilder(length);
        for (int i = 0; i < length; i++) {
            sb.append(ALPHANUM.charAt(RANDOM.nextInt(ALPHANUM.length())));
        }
        return sb.toString();
    }

    private static String maskUpi(String upi) {
        int at = upi.indexOf('@');
        String name = upi.substring(0, at);
        String visible = name.length() <= 2 ? name.substring(0, 1) : name.substring(0, 2);
        return visible + "***" + upi.substring(at);
    }

    private static String label(PaymentMethod method) {
        return switch (method) {
            case UPI -> "UPI";
            case CARD -> "card";
            case COD -> "cash on delivery";
        };
    }
}
