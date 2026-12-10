package com.zingzing.pharmacy.dto;

import com.zingzing.pharmacy.model.Medicine;
import jakarta.validation.constraints.*;

import java.math.BigDecimal;
import java.time.Instant;

public final class MedicineDtos {

    private MedicineDtos() {
    }

    public record MedicineDto(Long id, String name, String genericName, String manufacturer, String category,
                              String dosageForm, String strength, String description, BigDecimal price,
                              int stockQuantity, int reorderLevel, String stockStatus, boolean prescriptionRequired,
                              boolean active, Instant updatedAt) {

        public static MedicineDto from(Medicine m) {
            String stockStatus = m.getStockQuantity() <= 0 ? "OUT_OF_STOCK"
                    : m.getStockQuantity() <= m.getReorderLevel() ? "LOW_STOCK" : "IN_STOCK";
            return new MedicineDto(m.getId(), m.getName(), m.getGenericName(), m.getManufacturer(), m.getCategory(),
                    m.getDosageForm(), m.getStrength(), m.getDescription(), m.getPrice(), m.getStockQuantity(),
                    m.getReorderLevel(), stockStatus, m.isPrescriptionRequired(), m.isActive(), m.getUpdatedAt());
        }
    }

    public record MedicineRequest(
            @NotBlank(message = "Name is required") @Size(max = 140) String name,
            @Size(max = 140) String genericName,
            @Size(max = 140) String manufacturer,
            @NotBlank(message = "Category is required") @Size(max = 60) String category,
            @Size(max = 60) String dosageForm,
            @Size(max = 60) String strength,
            @Size(max = 1000) String description,
            @NotNull(message = "Price is required")
            @DecimalMin(value = "0.01", message = "Price must be greater than zero")
            @Digits(integer = 8, fraction = 2, message = "Price can have at most 2 decimals")
            BigDecimal price,
            @NotNull(message = "Stock quantity is required")
            @Min(value = 0, message = "Stock cannot be negative")
            @Max(value = 1_000_000, message = "Stock is unrealistically high")
            Integer stockQuantity,
            @Min(value = 0, message = "Reorder level cannot be negative") Integer reorderLevel,
            Boolean prescriptionRequired,
            Boolean active) {
    }

    public enum StockMode { SET, ADD, REMOVE }

    public record StockUpdateRequest(
            @NotNull(message = "Quantity is required")
            @Min(value = 0, message = "Quantity cannot be negative")
            @Max(value = 1_000_000, message = "Quantity is unrealistically high")
            Integer quantity,
            StockMode mode) {
    }
}
