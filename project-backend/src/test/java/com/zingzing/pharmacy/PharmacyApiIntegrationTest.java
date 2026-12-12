package com.zingzing.pharmacy;

import com.zingzing.pharmacy.config.AppProperties;
import com.zingzing.pharmacy.model.Medicine;
import com.zingzing.pharmacy.repository.MedicineRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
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

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("h2")
class PharmacyApiIntegrationTest {

    /** Random per-run demo passwords: no credentials are stored in the repository. */
    @DynamicPropertySource
    static void seedPasswords(DynamicPropertyRegistry registry) {
        registry.add("app.seed.admin-password", () -> "Adm" + UUID.randomUUID());
        registry.add("app.seed.user-password", () -> "Usr" + UUID.randomUUID());
    }

    @Autowired
    MockMvc mvc;
    @Autowired
    ObjectMapper json;
    @Autowired
    AppProperties properties;
    @Autowired
    MedicineRepository medicineRepository;

    // ---------- helpers ----------

    private String login(String email, String password) throws Exception {
        String body = mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("email", email, "password", password))))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        return json.readTree(body).get("token").asText();
    }

    private String adminToken() throws Exception {
        return login(properties.seed().adminEmail(), properties.seed().adminPassword());
    }

    private String userToken() throws Exception {
        return login(properties.seed().userEmail(), properties.seed().userPassword());
    }

    private String registerFreshUser() throws Exception {
        String email = "patient." + UUID.randomUUID().toString().substring(0, 8) + "@example.com";
        String body = mvc.perform(post("/api/auth/register").contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("fullName", "Test Patient", "email", email,
                                "password", "Secure123x", "phone", "+91 90000 00000"))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.user.role").value("USER"))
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

    private JsonNode read(ResultActions actions) throws Exception {
        return json.readTree(actions.andReturn().getResponse().getContentAsString());
    }

    private Medicine medicine(String name) {
        return medicineRepository.findAll().stream().filter(m -> m.getName().equals(name)).findFirst().orElseThrow();
    }

    private Map<String, Object> order(List<Map<String, Object>> items, Map<String, Object> payment) {
        return Map.of("items", items, "recipientName", "Rahul Verma",
                "deliveryAddress", "Flat 304, Lake View Apartments, Bengaluru 560038",
                "contactPhone", "+91 98450 20002", "payment", payment);
    }

    // ---------- tests ----------

    @Test
    void healthEndpointIsPublic() throws Exception {
        mvc.perform(get("/actuator/health")).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("UP"));
    }

    @Test
    void seededAccountsCanLoginAndBadPasswordIsRejected() throws Exception {
        assertThat(adminToken()).isNotBlank();
        assertThat(userToken()).isNotBlank();
        mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"" + properties.seed().userEmail() + "\",\"password\":\"wrong-pass1\"}"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void catalogIsSearchableAndFilterable() throws Exception {
        mvc.perform(get("/api/medicines").param("search", "paracet"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].name").value("Paracetamol"));
        JsonNode allergy = json.readTree(mvc.perform(get("/api/medicines").param("category", "Allergy"))
                .andReturn().getResponse().getContentAsString());
        assertThat(allergy).isNotEmpty();
        allergy.forEach(m -> assertThat(m.get("category").asText()).isEqualTo("Allergy"));
        JsonNode inStock = json.readTree(mvc.perform(get("/api/medicines").param("inStock", "true"))
                .andReturn().getResponse().getContentAsString());
        inStock.forEach(m -> assertThat(m.get("stockQuantity").asInt()).isPositive());
    }

    @Test
    void userPlacesOrderAtomicallyAndStockIsDecremented() throws Exception {
        String token = userToken();
        Medicine para = medicine("Paracetamol");
        Medicine cetirizine = medicine("Cetirizine");
        int paraBefore = para.getStockQuantity();
        int cetBefore = cetirizine.getStockQuantity();

        JsonNode created = read(call(post("/api/orders"), token, order(
                List.of(Map.of("medicineId", para.getId(), "quantity", 3),
                        Map.of("medicineId", cetirizine.getId(), "quantity", 2)),
                Map.of("method", "UPI", "upiId", "rahul.verma@okbank")))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("PLACED"))
                .andExpect(jsonPath("$.payment.status").value("PAID"))
                .andExpect(jsonPath("$.payment.detail").value("ra***@okbank"))
                .andExpect(jsonPath("$.statusHistory.length()").value(1)));

        String tracking = created.get("trackingNumber").asText();
        assertThat(tracking).startsWith("ZZP").hasSize(15);
        assertThat(medicine("Paracetamol").getStockQuantity()).isEqualTo(paraBefore - 3);
        assertThat(medicine("Cetirizine").getStockQuantity()).isEqualTo(cetBefore - 2);
        // 3 x 32.50 + 2 x 18.00 = 133.50 (+40 delivery below the free-delivery threshold)
        assertThat(created.get("subtotal").decimalValue()).isEqualByComparingTo("133.50");
        assertThat(created.get("totalAmount").decimalValue()).isEqualByComparingTo("173.50");

        call(get("/api/orders/track/" + tracking.toLowerCase()), token, null)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(created.get("id").asLong()));
        JsonNode mine = read(call(get("/api/orders"), token, null).andExpect(status().isOk()));
        assertThat(mine.findValuesAsText("trackingNumber")).contains(tracking);
    }

    @Test
    void insufficientStockRejectsWholeOrderWithoutTouchingStock() throws Exception {
        String token = userToken();
        Medicine oximeter = medicine("Pulse Oximeter");   // low stock
        Medicine bandages = medicine("Adhesive Bandages");
        int oxBefore = oximeter.getStockQuantity();
        int bandBefore = bandages.getStockQuantity();

        call(post("/api/orders"), token, order(
                List.of(Map.of("medicineId", bandages.getId(), "quantity", 1),
                        Map.of("medicineId", oximeter.getId(), "quantity", oxBefore + 1)),
                Map.of("method", "COD")))
                .andExpect(status().isConflict());

        assertThat(medicine("Pulse Oximeter").getStockQuantity()).isEqualTo(oxBefore);
        assertThat(medicine("Adhesive Bandages").getStockQuantity()).isEqualTo(bandBefore);

        call(post("/api/orders"), token, order(
                List.of(Map.of("medicineId", medicine("Atorvastatin").getId(), "quantity", 1)), Map.of("method", "COD")))
                .andExpect(status().isConflict());
    }

    @Test
    void invalidPaymentDetailsAreRejected() throws Exception {
        String token = userToken();
        Long id = medicine("Ibuprofen").getId();
        call(post("/api/orders"), token, order(List.of(Map.of("medicineId", id, "quantity", 1)),
                Map.of("method", "UPI", "upiId", "not-a-upi"))).andExpect(status().isBadRequest());
        call(post("/api/orders"), token, order(List.of(Map.of("medicineId", id, "quantity", 1)),
                Map.of("method", "CARD", "cardHolderName", "Rahul", "cardLast4", "12"))).andExpect(status().isBadRequest());
        call(post("/api/orders"), token, order(List.of(), Map.of("method", "COD"))).andExpect(status().isBadRequest());
    }

    @Test
    void roleBoundariesAreEnforced() throws Exception {
        String user = userToken();
        String admin = adminToken();
        mvc.perform(get("/api/orders")).andExpect(status().isUnauthorized());
        call(get("/api/admin/users"), user, null).andExpect(status().isForbidden());
        call(patch("/api/orders/1/status"), user, Map.of("status", "DELIVERED")).andExpect(status().isForbidden());
        call(post("/api/medicines"), user, Map.of("name", "X")).andExpect(status().isForbidden());
        // Admins manage orders but do not place them.
        call(post("/api/orders"), admin, order(List.of(Map.of("medicineId", medicine("Ibuprofen").getId(), "quantity", 1)),
                Map.of("method", "COD"))).andExpect(status().isForbidden());
    }

    @Test
    void usersCannotSeeOtherUsersOrders() throws Exception {
        String stranger = registerFreshUser();
        JsonNode demoOrders = read(call(get("/api/orders"), userToken(), null));
        long someoneElsesOrder = demoOrders.get(0).get("id").asLong();
        String tracking = demoOrders.get(0).get("trackingNumber").asText();
        call(get("/api/orders/" + someoneElsesOrder), stranger, null).andExpect(status().isNotFound());
        call(get("/api/orders/track/" + tracking), stranger, null).andExpect(status().isNotFound());
        JsonNode strangerOrders = read(call(get("/api/orders"), stranger, null));
        assertThat(strangerOrders).isEmpty();
    }

    @Test
    void adminAdvancesTrackingForwardOnlyWithHistory() throws Exception {
        String user = userToken();
        String admin = adminToken();
        JsonNode created = read(call(post("/api/orders"), user, order(
                List.of(Map.of("medicineId", medicine("Omeprazole").getId(), "quantity", 1)), Map.of("method", "COD")))
                .andExpect(status().isCreated()));
        long id = created.get("id").asLong();

        call(patch("/api/orders/" + id + "/status"), admin, Map.of("status", "PACKED", "location", "Hub A"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PACKED"))
                .andExpect(jsonPath("$.currentLocation").value("Hub A"))
                .andExpect(jsonPath("$.statusHistory.length()").value(3))
                .andExpect(jsonPath("$.statusHistory[1].status").value("VERIFIED"));

        call(patch("/api/orders/" + id + "/status"), admin, Map.of("status", "VERIFIED"))
                .andExpect(status().isBadRequest());

        call(patch("/api/orders/" + id + "/status"), admin, Map.of("status", "DELIVERED"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.payment.status").value("PAID"))
                .andExpect(jsonPath("$.statusHistory.length()").value(5));

        call(patch("/api/orders/" + id + "/status"), admin, Map.of("status", "DELIVERED"))
                .andExpect(status().isConflict());

        JsonNode all = read(call(get("/api/orders"), admin, null));
        assertThat(all.findValuesAsText("customerEmail")).contains(properties.seed().userEmail(), "ananya.rao@example.com");
    }

    @Test
    void adminManagesMedicinesAndStockSafely() throws Exception {
        String admin = adminToken();
        call(post("/api/medicines"), admin, Map.of("name", "", "category", "Pain Relief", "price", -1, "stockQuantity", 5))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.fieldErrors.name").exists())
                .andExpect(jsonPath("$.fieldErrors.price").exists());

        JsonNode created = read(call(post("/api/medicines"), admin, Map.of("name", "Zinc Tablets", "category",
                "Vitamins & Supplements", "price", 75.5, "stockQuantity", 12, "strength", "50 mg"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.stockStatus").value("IN_STOCK")));
        long id = created.get("id").asLong();

        call(patch("/api/medicines/" + id + "/stock"), admin, Map.of("quantity", 8, "mode", "ADD"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.stockQuantity").value(20));
        call(patch("/api/medicines/" + id + "/stock"), admin, Map.of("quantity", 25, "mode", "REMOVE"))
                .andExpect(status().isBadRequest());
        call(patch("/api/medicines/" + id + "/stock"), admin, Map.of("quantity", 5, "mode", "SET"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.stockStatus").value("LOW_STOCK"));

        call(put("/api/medicines/" + id), admin, Map.of("name", "Zinc Tablets", "category", "Vitamins & Supplements",
                "price", 80, "stockQuantity", 5, "active", false)).andExpect(status().isOk());
        mvc.perform(get("/api/medicines/" + id)).andExpect(status().isNotFound());
        call(get("/api/medicines").param("includeInactive", "true").param("search", "zinc"), admin, null)
                .andExpect(jsonPath("$[0].active").value(false));
    }

    @Test
    void adminManagesUsersWithGuardRails() throws Exception {
        String admin = adminToken();
        JsonNode users = read(call(get("/api/admin/users"), admin, null).andExpect(status().isOk()));
        long adminId = -1;
        for (JsonNode u : users) {
            if (u.get("email").asText().equals(properties.seed().adminEmail())) {
                adminId = u.get("id").asLong();
            }
        }
        call(patch("/api/admin/users/" + adminId), admin, Map.of("enabled", false)).andExpect(status().isBadRequest());
        call(patch("/api/admin/users/" + adminId), admin, Map.of("role", "USER")).andExpect(status().isBadRequest());

        String patientToken = registerFreshUser();
        long patientId = read(call(get("/api/auth/me"), patientToken, null)).get("id").asLong();
        call(get("/api/admin/users/" + patientId), admin, null)
                .andExpect(status().isOk()).andExpect(jsonPath("$.orderCount").value(0));

        call(patch("/api/admin/users/" + patientId), admin, Map.of("enabled", false))
                .andExpect(status().isOk()).andExpect(jsonPath("$.enabled").value(false));
        // Suspension applies immediately, even to an already-issued token.
        call(get("/api/orders"), patientToken, null).andExpect(status().isUnauthorized());

        call(patch("/api/admin/users/" + patientId), admin, Map.of("role", "SUPERUSER")).andExpect(status().isBadRequest());
    }
}
