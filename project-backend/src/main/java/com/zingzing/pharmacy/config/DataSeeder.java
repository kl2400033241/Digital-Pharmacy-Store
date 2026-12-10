package com.zingzing.pharmacy.config;

import com.zingzing.pharmacy.model.*;
import com.zingzing.pharmacy.repository.MedicineRepository;
import com.zingzing.pharmacy.repository.OrderRepository;
import com.zingzing.pharmacy.repository.UserRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.Instant;
import java.util.*;

/**
 * Seeds demo data for Zing Zing Pharmacy when the database is empty. Each data
 * set (accounts, medicines, orders) is seeded independently, so restarting
 * against a populated database changes nothing.
 */
@Component
public class DataSeeder implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(DataSeeder.class);

    private final AppProperties properties;
    private final UserRepository userRepository;
    private final MedicineRepository medicineRepository;
    private final OrderRepository orderRepository;
    private final PasswordEncoder passwordEncoder;

    public DataSeeder(AppProperties properties, UserRepository userRepository, MedicineRepository medicineRepository,
                      OrderRepository orderRepository, PasswordEncoder passwordEncoder) {
        this.properties = properties;
        this.userRepository = userRepository;
        this.medicineRepository = medicineRepository;
        this.orderRepository = orderRepository;
        this.passwordEncoder = passwordEncoder;
    }

    @Override
    @Transactional
    public void run(ApplicationArguments args) {
        AppProperties.Seed seed = properties.seed();
        if (seed == null || !seed.enabled()) {
            return;
        }
        if (userRepository.count() == 0) {
            seedUsers(seed);
        }
        if (medicineRepository.count() == 0) {
            seedMedicines();
        }
        if (orderRepository.count() == 0) {
            seedOrders(seed);
        }
    }

    private void seedUsers(AppProperties.Seed seed) {
        String adminPassword = resolvePassword(seed.adminPassword(), "ADMIN_PASSWORD", seed.adminEmail());
        String userPassword = resolvePassword(seed.userPassword(), "USER_PASSWORD", seed.userEmail());
        userRepository.save(user("Zing Zing Pharmacy Admin", seed.adminEmail(), adminPassword, Role.ADMIN,
                "+91 98450 10001", "Zing Zing Pharmacy HQ, 12 MG Road, Bengaluru 560001", true));
        userRepository.save(user("Rahul Verma", seed.userEmail(), userPassword, Role.USER,
                "+91 98450 20002", "Flat 304, Lake View Apartments, Indiranagar, Bengaluru 560038", true));
        // Sample customers for the user-management screen. They get random passwords nobody knows.
        userRepository.save(user("Ananya Rao", "ananya.rao@example.com", null, Role.USER,
                "+91 98860 30003", "22 Palm Grove Road, Koramangala, Bengaluru 560034", true));
        userRepository.save(user("Vikram Nair", "vikram.nair@example.com", null, Role.USER,
                "+91 99000 40004", "7 Temple Street, Jayanagar, Bengaluru 560011", false));
        log.info("Seeded demo accounts: admin={}, user={}", seed.adminEmail(), seed.userEmail());
    }

    /**
     * Uses the configured password, or generates a one-time random password and prints it
     * to the console so a local demo still works without any password stored in a file.
     */
    private String resolvePassword(String configured, String envName, String email) {
        if (configured != null && !configured.isBlank()) {
            return configured;
        }
        String generated = "Zz-" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        log.warn("{} is not set. Generated a one-time password for {}: {}  (set {} to choose your own)",
                envName, email, generated, envName);
        return generated;
    }

    private User user(String name, String email, String rawPassword, Role role, String phone, String address,
                      boolean enabled) {
        User u = new User();
        u.setFullName(name);
        u.setEmail(email.trim().toLowerCase(Locale.ROOT));
        u.setPasswordHash(passwordEncoder.encode(
                rawPassword != null && !rawPassword.isBlank() ? rawPassword : UUID.randomUUID().toString()));
        u.setRole(role);
        u.setPhone(phone);
        u.setAddress(address);
        u.setEnabled(enabled);
        return u;
    }

    private void seedMedicines() {
        List<Medicine> list = List.of(
                med("Paracetamol", "Acetaminophen", "HealWell Life Sciences", "Pain Relief", "Tablet", "650 mg",
                        "Relieves fever and mild to moderate pain. Strip of 15 tablets.", "32.50", 240, false),
                med("Ibuprofen", "Ibuprofen", "MediCore Pharma", "Pain Relief", "Tablet", "400 mg",
                        "Anti-inflammatory pain reliever for headaches, muscle and joint pain. Strip of 10.", "28.00", 180, false),
                med("Diclofenac Gel", "Diclofenac Diethylamine", "ZingCare Labs", "Pain Relief", "Gel", "1% w/w",
                        "Topical gel for sprains, back ache and joint pain. 30 g tube.", "115.00", 8, false),
                med("Cetirizine", "Cetirizine Hydrochloride", "HealWell Life Sciences", "Allergy", "Tablet", "10 mg",
                        "Antihistamine for sneezing, runny nose and itchy eyes. Strip of 10.", "18.00", 300, false),
                med("Levocetirizine", "Levocetirizine", "Sunrise Remedies", "Allergy", "Tablet", "5 mg",
                        "Long-acting relief from seasonal allergies. Strip of 10.", "54.00", 6, false),
                med("Amoxicillin", "Amoxicillin Trihydrate", "MediCore Pharma", "Antibiotics", "Capsule", "500 mg",
                        "Broad-spectrum antibiotic. Prescription required. Strip of 10 capsules.", "96.00", 120, true),
                med("Azithromycin", "Azithromycin", "ZingCare Labs", "Antibiotics", "Tablet", "500 mg",
                        "Macrolide antibiotic for respiratory infections. Prescription required. Strip of 3.", "119.00", 75, true),
                med("Metformin", "Metformin Hydrochloride", "GlucoCare Pharma", "Diabetes Care", "Tablet", "500 mg",
                        "First-line therapy for type 2 diabetes. Prescription required. Strip of 20.", "42.00", 200, true),
                med("Glucometer Test Strips", "Blood Glucose Strips", "GlucoCare Devices", "Diabetes Care", "Strip", "50 strips",
                        "Test strips compatible with standard glucometers. Pack of 50.", "899.00", 40, false),
                med("Amlodipine", "Amlodipine Besylate", "CardioNova", "Heart Care", "Tablet", "5 mg",
                        "Calcium channel blocker for blood pressure. Prescription required. Strip of 15.", "38.00", 150, true),
                med("Atorvastatin", "Atorvastatin Calcium", "CardioNova", "Heart Care", "Tablet", "10 mg",
                        "Lowers cholesterol and cardiovascular risk. Prescription required. Strip of 15.", "86.00", 0, true),
                med("Vitamin D3", "Cholecalciferol", "NutriVita", "Vitamins & Supplements", "Capsule", "60000 IU",
                        "Weekly vitamin D supplement for bone health. Pack of 4 softgels.", "129.00", 160, false),
                med("Multivitamin Daily", "Multivitamin & Minerals", "NutriVita", "Vitamins & Supplements", "Tablet", "1 tablet/day",
                        "Daily essential vitamins and minerals. Bottle of 60 tablets.", "349.00", 90, false),
                med("Vitamin C Chewable", "Ascorbic Acid", "Sunrise Remedies", "Vitamins & Supplements", "Chewable Tablet", "500 mg",
                        "Orange-flavoured immunity support. Bottle of 30.", "149.00", 9, false),
                med("Omeprazole", "Omeprazole", "ZingCare Labs", "Digestive Health", "Capsule", "20 mg",
                        "Reduces stomach acid for heartburn and reflux. Strip of 15.", "64.00", 210, false),
                med("Oral Rehydration Salts", "ORS (WHO formula)", "HealWell Life Sciences", "Digestive Health", "Powder", "21 g sachet",
                        "Restores fluids and electrolytes. Orange flavour, pack of 5 sachets.", "95.00", 130, false),
                med("Cough Syrup", "Dextromethorphan + Chlorpheniramine", "Sunrise Remedies", "Cold & Cough", "Syrup", "100 ml",
                        "Relief from dry cough and cold symptoms. 100 ml bottle.", "112.00", 70, false),
                med("Saline Nasal Spray", "Sodium Chloride 0.65%", "MediCore Pharma", "Cold & Cough", "Spray", "20 ml",
                        "Gentle drug-free relief for nasal congestion.", "89.00", 55, false),
                med("Antiseptic Liquid", "Chloroxylenol", "ZingCare Labs", "First Aid", "Liquid", "250 ml",
                        "For first-aid cuts, grazes and personal hygiene.", "135.00", 85, false),
                med("Adhesive Bandages", "Sterile Strips", "CareFirst", "First Aid", "Bandage", "Pack of 20",
                        "Breathable waterproof bandages in assorted sizes.", "60.00", 240, false),
                med("Digital Thermometer", "Clinical Thermometer", "CareFirst", "Devices", "Device", "1 unit",
                        "Fast 10-second reading with fever alert.", "249.00", 35, false),
                med("Pulse Oximeter", "Fingertip SpO2 Monitor", "CareFirst", "Devices", "Device", "1 unit",
                        "Measures blood oxygen saturation and pulse rate.", "1299.00", 4, false)
        );
        medicineRepository.saveAll(list);
        log.info("Seeded {} medicines", list.size());
    }

    private Medicine med(String name, String generic, String maker, String category, String form, String strength,
                         String description, String price, int stock, boolean rx) {
        Medicine m = new Medicine();
        m.setName(name);
        m.setGenericName(generic);
        m.setManufacturer(maker);
        m.setCategory(category);
        m.setDosageForm(form);
        m.setStrength(strength);
        m.setDescription(description);
        m.setPrice(new BigDecimal(price));
        m.setStockQuantity(stock);
        m.setReorderLevel(10);
        m.setPrescriptionRequired(rx);
        m.setActive(true);
        return m;
    }

    private void seedOrders(AppProperties.Seed seed) {
        Optional<User> demoUser = userRepository.findByEmailIgnoreCase(seed.userEmail());
        Optional<User> ananya = userRepository.findByEmailIgnoreCase("ananya.rao@example.com");
        Map<String, Medicine> byName = new HashMap<>();
        medicineRepository.findAll().forEach(m -> byName.put(m.getName(), m));
        if (demoUser.isEmpty() || byName.isEmpty()) {
            return;
        }
        String admin = seed.adminEmail();
        Instant now = Instant.now();

        demoUser.ifPresent(u -> {
            orderRepository.save(order(u, "ZZPDEMO001", now.minus(Duration.ofDays(6)), OrderStatus.DELIVERED,
                    PaymentMethod.UPI, "ra***@okbank", byName, admin,
                    Map.of("Paracetamol", 2, "Vitamin D3", 1, "Cetirizine", 1)));
            orderRepository.save(order(u, "ZZPDEMO002", now.minus(Duration.ofDays(1)), OrderStatus.OUT_FOR_DELIVERY,
                    PaymentMethod.CARD, "VISA •••• 4242", byName, admin,
                    Map.of("Glucometer Test Strips", 1, "Omeprazole", 2)));
            orderRepository.save(order(u, "ZZPDEMO003", now.minus(Duration.ofHours(5)), OrderStatus.VERIFIED,
                    PaymentMethod.COD, "Pay on delivery", byName, admin,
                    Map.of("Cough Syrup", 1, "Saline Nasal Spray", 1)));
        });
        ananya.ifPresent(u -> orderRepository.save(order(u, "ZZPDEMO004", now.minus(Duration.ofHours(20)),
                OrderStatus.PACKED, PaymentMethod.UPI, "an***@okicici", byName, admin,
                Map.of("Multivitamin Daily", 1, "Adhesive Bandages", 2))));
        log.info("Seeded sample orders with tracking history");
    }

    private Order order(User user, String tracking, Instant placedAt, OrderStatus reached, PaymentMethod method,
                        String paymentDetail, Map<String, Medicine> catalog, String adminEmail,
                        Map<String, Integer> lines) {
        Order o = new Order();
        o.setUser(user);
        o.setTrackingNumber(tracking);
        o.setRecipientName(user.getFullName());
        o.setDeliveryAddress(user.getAddress());
        o.setContactPhone(user.getPhone());
        o.setPlacedAt(placedAt);

        BigDecimal subtotal = BigDecimal.ZERO;
        for (Map.Entry<String, Integer> line : new TreeMap<>(lines).entrySet()) {
            Medicine m = catalog.get(line.getKey());
            if (m == null) {
                continue;
            }
            OrderItem item = new OrderItem();
            item.setMedicine(m);
            item.setMedicineName(m.getName() + (m.getStrength() != null ? " " + m.getStrength() : ""));
            item.setUnitPrice(m.getPrice());
            item.setQuantity(line.getValue());
            item.setLineTotal(m.getPrice().multiply(BigDecimal.valueOf(line.getValue())).setScale(2, RoundingMode.HALF_UP));
            o.addItem(item);
            subtotal = subtotal.add(item.getLineTotal());
        }
        BigDecimal fee = subtotal.compareTo(new BigDecimal("499.00")) >= 0 ? new BigDecimal("0.00") : new BigDecimal("40.00");
        o.setSubtotal(subtotal.setScale(2, RoundingMode.HALF_UP));
        o.setDeliveryFee(fee);
        o.setTotalAmount(subtotal.add(fee).setScale(2, RoundingMode.HALF_UP));

        boolean delivered = reached == OrderStatus.DELIVERED;
        boolean paid = method != PaymentMethod.COD || delivered;
        o.setPaymentMethod(method);
        o.setPaymentStatus(paid ? PaymentStatus.PAID : PaymentStatus.PENDING);
        o.setPaymentReference("PAY-" + method.name() + "-DEMO" + tracking.substring(tracking.length() - 3));
        o.setPaymentDetail(paymentDetail);
        o.setPaidAt(paid ? placedAt : null);
        o.setStatus(reached);

        String[][] steps = {
                {"Order placed. " + (method == PaymentMethod.COD ? "Payment will be collected on delivery." : "Payment received."),
                        "Zing Zing Pharmacy order desk"},
                {"Prescription and order verified by the pharmacist.", "Zing Zing Pharmacy verification desk, Indiranagar"},
                {"Medicines packed and sealed for dispatch.", "Zing Zing Pharmacy dispatch hub, Bengaluru"},
                {"Out for delivery with our delivery partner.", "Bengaluru East delivery route"},
                {"Delivered and handed over to the customer.", "Delivered to customer"}
        };
        Duration[] offsets = {Duration.ZERO, Duration.ofHours(2), Duration.ofHours(6), Duration.ofHours(18), Duration.ofHours(26)};
        for (OrderStatus step : OrderStatus.values()) {
            if (step.isAfter(reached)) {
                break;
            }
            int i = step.ordinal();
            Instant at = placedAt.plus(offsets[i]);
            o.addHistory(new OrderStatusHistory(step, steps[i][0], steps[i][1],
                    i == 0 ? user.getEmail() : adminEmail, at));
            o.setCurrentLocation(steps[i][1]);
        }
        o.setEstimatedDelivery(delivered ? placedAt.plus(offsets[4]) : placedAt.plus(Duration.ofDays(3)));
        return o;
    }
}
