package com.zingzing.pharmacy.model;

/**
 * Fulfilment milestones, in the order an order moves through them.
 */
public enum OrderStatus {
    PLACED,
    VERIFIED,
    PACKED,
    OUT_FOR_DELIVERY,
    DELIVERED;

    public boolean isAfter(OrderStatus other) {
        return ordinal() > other.ordinal();
    }
}
