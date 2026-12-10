package com.zingzing.pharmacy.model;

import jakarta.persistence.*;

import java.time.Instant;

@Entity
@Table(name = "order_status_history")
public class OrderStatusHistory {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "order_id", nullable = false)
    private Order order;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 30)
    private OrderStatus status;

    @Column(length = 300)
    private String note;

    @Column(length = 120)
    private String location;

    @Column(nullable = false, length = 160)
    private String changedBy;

    @Column(nullable = false)
    private Instant changedAt;

    public OrderStatusHistory() {
    }

    public OrderStatusHistory(OrderStatus status, String note, String location, String changedBy, Instant changedAt) {
        this.status = status;
        this.note = note;
        this.location = location;
        this.changedBy = changedBy;
        this.changedAt = changedAt;
    }

    public Long getId() { return id; }
    public Order getOrder() { return order; }
    public void setOrder(Order order) { this.order = order; }
    public OrderStatus getStatus() { return status; }
    public String getNote() { return note; }
    public String getLocation() { return location; }
    public String getChangedBy() { return changedBy; }
    public Instant getChangedAt() { return changedAt; }
}
