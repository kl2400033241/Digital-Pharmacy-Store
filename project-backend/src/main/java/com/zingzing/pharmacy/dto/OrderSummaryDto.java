package com.zingzing.pharmacy.dto;

import com.zingzing.pharmacy.model.*;

import java.math.BigDecimal;
import java.time.Instant;

public record OrderSummaryDto(Long id, String trackingNumber, OrderStatus status, PaymentMethod paymentMethod,
                              PaymentStatus paymentStatus, BigDecimal totalAmount, int itemCount,
                              String customerName, String customerEmail, Instant placedAt, Instant updatedAt) {

    public static OrderSummaryDto from(Order o) {
        int count = o.getItems().stream().mapToInt(OrderItem::getQuantity).sum();
        return new OrderSummaryDto(o.getId(), o.getTrackingNumber(), o.getStatus(), o.getPaymentMethod(),
                o.getPaymentStatus(), o.getTotalAmount(), count, o.getUser().getFullName(), o.getUser().getEmail(),
                o.getPlacedAt(), o.getUpdatedAt());
    }
}
