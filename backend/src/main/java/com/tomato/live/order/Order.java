package com.tomato.live.order;

import jakarta.persistence.*;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.math.BigDecimal;
import java.time.Instant;

@Entity
@Table(name = "orders")
public class Order {

    @Id
    @Column(length = 64)
    private String id;

    @Column(name = "customer_id", nullable = false, length = 64)
    private String customerId;

    @Column(name = "restaurant_id", nullable = false, length = 64)
    private String restaurantId;

    @Column(name = "assigned_rider_id", length = 64)
    private String assignedRiderId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 24)
    private OrderStatus status;

    @Enumerated(EnumType.STRING)
    @Column(name = "payment_status", nullable = false, length = 24)
    private PaymentStatus paymentStatus;

    @Column(nullable = false, precision = 12, scale = 2)
    private BigDecimal total;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "items_json", nullable = false, columnDefinition = "json")
    private String itemsJson;

    @Column(name = "pickup_lat", nullable = false)
    private double pickupLat;

    @Column(name = "pickup_lng", nullable = false)
    private double pickupLng;

    @Column(name = "drop_lat", nullable = false)
    private double dropLat;

    @Column(name = "drop_lng", nullable = false)
    private double dropLng;

    @Column(name = "prep_time_minutes", nullable = false)
    private int prepTimeMinutes;

    @Column(length = 500)
    private String notes;

    @Version
    @Column(nullable = false)
    private long version;

    @Column(name = "placed_at", nullable = false)
    private Instant placedAt;

    @Column(name = "accepted_at")
    private Instant acceptedAt;

    @Column(name = "ready_at")
    private Instant readyAt;

    @Column(name = "assigned_at")
    private Instant assignedAt;

    @Column(name = "picked_up_at")
    private Instant pickedUpAt;

    @Column(name = "delivered_at")
    private Instant deliveredAt;

    @Column(name = "cancelled_at")
    private Instant cancelledAt;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected Order() {}

    public Order(
            String id,
            String customerId,
            String restaurantId,
            BigDecimal total,
            String itemsJson,
            double pickupLat,
            double pickupLng,
            double dropLat,
            double dropLng,
            int prepTimeMinutes,
            String notes,
            Instant now
    ) {
        this.id = id;
        this.customerId = customerId;
        this.restaurantId = restaurantId;
        this.status = OrderStatus.PLACED;
        this.paymentStatus = PaymentStatus.PENDING;
        this.total = total;
        this.itemsJson = itemsJson;
        this.pickupLat = pickupLat;
        this.pickupLng = pickupLng;
        this.dropLat = dropLat;
        this.dropLng = dropLng;
        this.prepTimeMinutes = prepTimeMinutes;
        this.notes = notes;
        this.placedAt = now;
        this.createdAt = now;
        this.updatedAt = now;
    }

    public String getId() { return id; }
    public String getCustomerId() { return customerId; }
    public String getRestaurantId() { return restaurantId; }
    public String getAssignedRiderId() { return assignedRiderId; }
    public OrderStatus getStatus() { return status; }
    public PaymentStatus getPaymentStatus() { return paymentStatus; }
    public BigDecimal getTotal() { return total; }
    public String getItemsJson() { return itemsJson; }
    public double getPickupLat() { return pickupLat; }
    public double getPickupLng() { return pickupLng; }
    public double getDropLat() { return dropLat; }
    public double getDropLng() { return dropLng; }
    public int getPrepTimeMinutes() { return prepTimeMinutes; }
    public String getNotes() { return notes; }
    public long getVersion() { return version; }
    public Instant getPlacedAt() { return placedAt; }
    public Instant getAcceptedAt() { return acceptedAt; }
    public Instant getReadyAt() { return readyAt; }
    public Instant getAssignedAt() { return assignedAt; }
    public Instant getPickedUpAt() { return pickedUpAt; }
    public Instant getDeliveredAt() { return deliveredAt; }
    public Instant getCancelledAt() { return cancelledAt; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getUpdatedAt() { return updatedAt; }

    public void setAssignedRiderId(String assignedRiderId) { this.assignedRiderId = assignedRiderId; }
    public void setAssignedAt(Instant assignedAt) { this.assignedAt = assignedAt; }
    public void setPaymentStatus(PaymentStatus paymentStatus) { this.paymentStatus = paymentStatus; }

    public void markAccepted(Instant now) {
        this.status = OrderStatus.ACCEPTED;
        this.paymentStatus = PaymentStatus.PAID;
        this.acceptedAt = now;
        this.updatedAt = now;
    }

    public void markReady(Instant now) {
        this.status = OrderStatus.READY;
        this.readyAt = now;
        this.updatedAt = now;
    }

    public void markPickedUp(Instant now) {
        this.status = OrderStatus.PICKED_UP;
        this.pickedUpAt = now;
        this.updatedAt = now;
    }

    public void markDelivered(Instant now) {
        this.status = OrderStatus.DELIVERED;
        this.deliveredAt = now;
        this.updatedAt = now;
    }

    public void markCancelled(Instant now) {
        this.status = OrderStatus.CANCELLED;
        if (this.paymentStatus == PaymentStatus.PAID) {
            this.paymentStatus = PaymentStatus.REFUND_PENDING;
        }
        this.cancelledAt = now;
        this.updatedAt = now;
    }
}
