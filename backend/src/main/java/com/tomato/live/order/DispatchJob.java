package com.tomato.live.order;

import jakarta.persistence.*;
import java.time.Instant;

@Entity
@Table(name = "dispatch_jobs")
public class DispatchJob {

    @Id
    @Column(length = 64)
    private String id;

    @Column(name = "order_id", nullable = false, unique = true, length = 64)
    private String orderId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 24)
    private DispatchJobStatus status;

    @Column(nullable = false)
    private int attempt;

    @Column(name = "max_attempts", nullable = false)
    private int maxAttempts;

    @Column(name = "radius_km", nullable = false)
    private double radiusKm;

    @Column(nullable = false)
    private int priority;

    @Column(name = "next_attempt_at", nullable = false)
    private Instant nextAttemptAt;

    @Column(name = "locked_until")
    private Instant lockedUntil;

    @Column(name = "locked_by", length = 80)
    private String lockedBy;

    @Column(name = "last_error", length = 500)
    private String lastError;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected DispatchJob() {}

    public DispatchJob(
            String id,
            String orderId,
            int maxAttempts,
            double radiusKm,
            Instant now
    ) {
        this.id = id;
        this.orderId = orderId;
        this.status = DispatchJobStatus.PENDING;
        this.attempt = 0;
        this.maxAttempts = maxAttempts;
        this.radiusKm = radiusKm;
        this.priority = 0;
        this.nextAttemptAt = now;
        this.createdAt = now;
        this.updatedAt = now;
    }

    public String getId() { return id; }
    public String getOrderId() { return orderId; }
    public DispatchJobStatus getStatus() { return status; }
    public int getAttempt() { return attempt; }
    public int getMaxAttempts() { return maxAttempts; }
    public double getRadiusKm() { return radiusKm; }
    public int getPriority() { return priority; }
    public Instant getNextAttemptAt() { return nextAttemptAt; }
    public Instant getLockedUntil() { return lockedUntil; }
    public String getLockedBy() { return lockedBy; }
    public String getLastError() { return lastError; }

    public void setStatus(DispatchJobStatus status, Instant now) {
        this.status = status;
        this.updatedAt = now;
        this.lockedUntil = null;
        this.lockedBy = null;
    }

    public void claim(String workerId, Instant leaseUntil, Instant now) {
        this.lockedBy = workerId;
        this.lockedUntil = leaseUntil;
        this.updatedAt = now;
    }

    public void scheduleWaitingOffer(Instant expiresAt, int priority, double radiusKm, Instant now) {
        this.status = DispatchJobStatus.WAITING_OFFER;
        this.attempt += 1;
        this.priority = priority;
        this.radiusKm = radiusKm;
        this.nextAttemptAt = expiresAt;
        this.lockedBy = null;
        this.lockedUntil = null;
        this.lastError = null;
        this.updatedAt = now;
    }

    public void rescheduleWaitingOffer(Instant expiresAt, Instant now) {
        this.status = DispatchJobStatus.WAITING_OFFER;
        this.nextAttemptAt = expiresAt;
        this.lockedBy = null;
        this.lockedUntil = null;
        this.updatedAt = now;
    }

    public void scheduleRetry(Instant nextAttemptAt, int priority, double radiusKm, String reason, Instant now) {
        this.status = DispatchJobStatus.PENDING;
        this.attempt += 1;
        this.priority = priority;
        this.radiusKm = radiusKm;
        this.nextAttemptAt = nextAttemptAt;
        this.lockedBy = null;
        this.lockedUntil = null;
        this.lastError = reason != null && reason.length() > 500 ? reason.substring(0, 500) : reason;
        this.updatedAt = now;
    }

    public void markExhausted(String reason, Instant now) {
        this.status = DispatchJobStatus.EXHAUSTED;
        this.lockedBy = null;
        this.lockedUntil = null;
        this.lastError = reason != null && reason.length() > 500 ? reason.substring(0, 500) : reason;
        this.updatedAt = now;
    }

    public void wakeUp(Instant now) {
        this.status = DispatchJobStatus.PENDING;
        this.nextAttemptAt = now;
        this.lockedBy = null;
        this.lockedUntil = null;
        this.updatedAt = now;
    }
}
