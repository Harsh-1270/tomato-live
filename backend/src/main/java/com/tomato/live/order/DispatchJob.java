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
}
