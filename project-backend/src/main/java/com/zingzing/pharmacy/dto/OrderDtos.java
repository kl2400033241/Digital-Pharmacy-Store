package com.zingzing.pharmacy.dto;

import com.zingzing.pharmacy.model.*;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

public final class OrderDtos {

    private OrderDtos() {
    }

    public record OrderItemRequest(
            @NotNull(message = "Medicine is required") Long medicineId,
            @NotNull(message = "Quantity is required")
            @Min(value = 1, message = "Quantity must be at least 1")
            @Max(value = 50, message = "At most 50 units of one medicine per order")
            Integer quantity) {
    }

    /**
     * Payment details. For cards only the holder name and the last four digits are
     * accepted: the full card number never reaches the server.
     */
    public record PaymentRequest(
            @NotNull(message = "Payment method is required") PaymentMethod method,
            @Size(max = 80) String upiId,
            @Size(max = 80) String cardHolderName,
            @Pattern(regexp = "^$|^\\d{4}$", message = "Card last four digits must be 4 digits") String cardLast4,
            @Size(max = 20) String cardBrand) {
    }

    public record PlaceOrderRequest(
            @NotEmpty(message = "Your cart is empty") @Size(max = 30, message = "Too many items in one order")
            List<@Valid @NotNull OrderItemRequest> items,
            @NotBlank(message = "Recipient name is required") @Size(max = 120) String recipientName,
            @NotBlank(message = "Delivery address is required") @Size(min = 10, max = 500, message = "Enter a complete delivery address")
            String deliveryAddress,
            @NotBlank(message = "Contact phone is required")
            @Pattern(regexp = "^[+0-9][0-9 -]{6,18}$", message = "Enter a valid phone number") String contactPhone,
            @NotNull(message = "Payment details are required") @Valid PaymentRequest payment,
            @Size(max = 40, message = "Invalid prescription reference") String prescriptionReference) {
    }

    public record UpdateStatusRequest(
            @NotNull(message = "Status is required") OrderStatus status,
            @Size(max = 300) String note,
            @Size(max = 120) String location) {
    }

    public record OrderItemDto(Long id, Long medicineId, String medicineName, BigDecimal unitPrice, int quantity,
                               BigDecimal lineTotal) {
        static OrderItemDto from(OrderItem i) {
            return new OrderItemDto(i.getId(), i.getMedicine().getId(), i.getMedicineName(), i.getUnitPrice(),
                    i.getQuantity(), i.getLineTotal());
        }
    }

    public record StatusHistoryDto(OrderStatus status, String note, String location, String changedBy, Instant changedAt) {
        static StatusHistoryDto from(OrderStatusHistory h) {
            return new StatusHistoryDto(h.getStatus(), h.getNote(), h.getLocation(), h.getChangedBy(), h.getChangedAt());
        }
    }

    public record PaymentDto(PaymentMethod method, PaymentStatus status, String reference, String detail, Instant paidAt) {
    }

    public record OrderDto(Long id, String trackingNumber, OrderStatus status, List<OrderStatus> milestones,
                           String customerName, String customerEmail, String recipientName, String deliveryAddress,
                           String contactPhone, String currentLocation, Instant estimatedDelivery,
                           BigDecimal subtotal, BigDecimal deliveryFee, BigDecimal totalAmount, PaymentDto payment,
                           List<OrderItemDto> items, List<StatusHistoryDto> statusHistory,
                           Instant placedAt, Instant updatedAt, String prescriptionReference) {

        public static OrderDto from(Order o) {
            return new OrderDto(o.getId(), o.getTrackingNumber(), o.getStatus(), List.of(OrderStatus.values()),
                    o.getUser().getFullName(), o.getUser().getEmail(), o.getRecipientName(), o.getDeliveryAddress(),
                    o.getContactPhone(), o.getCurrentLocation(), o.getEstimatedDelivery(), o.getSubtotal(),
                    o.getDeliveryFee(), o.getTotalAmount(),
                    new PaymentDto(o.getPaymentMethod(), o.getPaymentStatus(), o.getPaymentReference(),
                            o.getPaymentDetail(), o.getPaidAt()),
                    o.getItems().stream().map(OrderItemDto::from).toList(),
                    o.getStatusHistory().stream().map(StatusHistoryDto::from).toList(),
                    o.getPlacedAt(), o.getUpdatedAt(), o.getPrescriptionReference());
        }
    }

    public record DashboardDto(long totalOrders, long activeOrders, long deliveredOrders, BigDecimal revenue,
                               long medicines, long lowStockMedicines, long users) {
    }
}
