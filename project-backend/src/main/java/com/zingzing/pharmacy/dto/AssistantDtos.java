package com.zingzing.pharmacy.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.zingzing.pharmacy.dto.OrderDtos.PaymentRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

public final class AssistantDtos {

    private AssistantDtos() {
    }

    public record ChatRequest(@NotBlank(message = "Type a message") @Size(max = 1000, message = "Message is too long")
                              String message) {
    }

    /**
     * A rich block rendered in the chat stream: medicines, orderPreview, orderTracking, orderList,
     * inventoryReport, salesReport, reconciliationReport or llmInsights.
     */
    public record Card(String type, Object data) {
    }

    /** level: info, warning or danger. code: a stable identifier the UI can style. */
    public record Notice(String level, String code, String message) {
    }

    /** telemetryId identifies the recorded call so the user can rate the reply (thumbs up / down). */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record ChatResponse(String reply, String engine, String model, List<Card> cards, List<Notice> notices,
                               List<String> suggestions, Instant at, String telemetryId) {
    }

    public record ModelOption(String id, String label) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record StatusResponse(String engine, String model, String modelLabel, String keySource, boolean keyActive,
                                 String keyHint, List<ModelOption> models, String lastEngine, String lastModel,
                                 boolean orderingEnabled, boolean analyticsAvailable, boolean prescriptionScanEnabled,
                                 String prescriptionEngine, List<String> suggestions, String keyProblem) {
    }

    /** apiKey: stored only in server memory for the caller's session. clearKey: forget it. */
    public record SettingsRequest(@Size(max = 256, message = "API key is too long") String apiKey,
                                  @Size(max = 64) String model,
                                  Boolean clearKey) {
    }

    // ---------- order preview / confirmation ----------

    public record PreviewLine(Long medicineId, String name, String strength, String category, BigDecimal unitPrice,
                              int quantity, BigDecimal lineTotal, int stock, String stockStatus,
                              boolean prescriptionRequired, boolean included, String issue) {
    }

    public record UnresolvedItem(String query, int quantity, String reason, List<String> suggestions) {
    }

    public record DeliveryDefaults(String recipientName, String deliveryAddress, String contactPhone) {
    }

    public record OrderPreview(String previewId, String source, List<PreviewLine> lines, List<UnresolvedItem> unresolved,
                               int itemCount, BigDecimal subtotal, BigDecimal deliveryFee, BigDecimal total,
                               BigDecimal freeDeliveryThreshold, boolean prescriptionRequired, boolean canConfirm,
                               List<String> blockers, DeliveryDefaults delivery, Instant expiresAt) {
    }

    public record ConfirmOrderRequest(
            @NotBlank(message = "Recipient name is required") @Size(max = 120) String recipientName,
            @NotBlank(message = "Delivery address is required")
            @Size(min = 10, max = 500, message = "Enter a complete delivery address") String deliveryAddress,
            @NotBlank(message = "Contact phone is required")
            @Pattern(regexp = "^[+0-9][0-9 -]{6,18}$", message = "Enter a valid phone number") String contactPhone,
            @NotNull(message = "Payment details are required") @Valid PaymentRequest payment,
            boolean prescriptionAcknowledged) {
    }
}
