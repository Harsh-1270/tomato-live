package com.tomato.live.dispatch;

import jakarta.persistence.*;
import java.time.Instant;

@Entity
@Table(name = "dispatch_offers")
public class DispatchOffer {

    @Id
    @Column(length = 64)
    private String id;

    @Column(name = "order_id", nullable = false, length = 64)
    private String orderId;

    @Column(name = "rider_id", nullable = false, length = 64)
    private String riderId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 24)
    private DispatchOfferStatus status;

    @Column(name = "round_number", nullable = false)
    private int roundNumber;

    @Column(name = "distance_km")
    private Double distanceKm;

    @Column(nullable = false)
    private boolean batched;

    @Column(name = "batch_with_order_id", length = 64)
    private String batchWithOrderId;

    @Column(name = "detour_km")
    private Double detourKm;

    @Column(name = "expires_at", nullable = false)
    private Instant expiresAt;

    @Column(name = "responded_at")
    private Instant respondedAt;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    // MySQL 8 STORED generated columns — never written by Hibernate
    @Column(name = "accepted_order_key", insertable = false, updatable = false, length = 64)
    private String acceptedOrderKey;

    @Column(name = "pending_order_key", insertable = false, updatable = false, length = 64)
    private String pendingOrderKey;

    protected DispatchOffer() {}

    public DispatchOffer(
            String id,
            String orderId,
            String riderId,
            int roundNumber,
            Double distanceKm,
            boolean batched,
            String batchWithOrderId,
            Double detourKm,
            Instant expiresAt,
            Instant createdAt
    ) {
        this.id = id;
        this.orderId = orderId;
        this.riderId = riderId;
        this.status = DispatchOfferStatus.PENDING;
        this.roundNumber = roundNumber;
        this.distanceKm = distanceKm;
        this.batched = batched;
        this.batchWithOrderId = batchWithOrderId;
        this.detourKm = detourKm;
        this.expiresAt = expiresAt;
        this.createdAt = createdAt;
    }

    public String getId() { return id; }
    public String getOrderId() { return orderId; }
    public String getRiderId() { return riderId; }
    public DispatchOfferStatus getStatus() { return status; }
    public int getRoundNumber() { return roundNumber; }
    public Double getDistanceKm() { return distanceKm; }
    public boolean isBatched() { return batched; }
    public String getBatchWithOrderId() { return batchWithOrderId; }
    public Double getDetourKm() { return detourKm; }
    public Instant getExpiresAt() { return expiresAt; }
    public Instant getRespondedAt() { return respondedAt; }
    public Instant getCreatedAt() { return createdAt; }

    public void accept(Instant now) {
        this.status = DispatchOfferStatus.ACCEPTED;
        this.respondedAt = now;
    }

    public void expire(Instant now) {
        this.status = DispatchOfferStatus.EXPIRED;
        this.respondedAt = now;
    }

    public void reject(Instant now) {
        this.status = DispatchOfferStatus.REJECTED;
        this.respondedAt = now;
    }

    public void supersede(Instant now) {
        this.status = DispatchOfferStatus.SUPERSEDED;
        this.respondedAt = now;
    }

    public void cancel(Instant now) {
        this.status = DispatchOfferStatus.CANCELLED;
        this.respondedAt = now;
    }
}
