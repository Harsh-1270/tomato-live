package com.tomato.live.payment;

import jakarta.persistence.*;
import java.math.BigDecimal;
import java.time.Instant;

@Entity
@Table(name = "webhook_events")
public class WebhookEvent {

    @Id
    @Column(length = 64)
    private String id;

    @Column(name = "event_id", nullable = false, unique = true, length = 128)
    private String eventId;

    @Column(name = "event_type", nullable = false, length = 64)
    private String eventType;

    @Column(name = "order_id", length = 64)
    private String orderId;

    @Column(name = "payload_hash", nullable = false, length = 64)
    private String payloadHash;

    @Column(precision = 12, scale = 2)
    private BigDecimal amount;

    @Column(nullable = false, length = 40)
    private String outcome;

    @Column(name = "processed_at", nullable = false)
    private Instant processedAt;

    protected WebhookEvent() {}

    public WebhookEvent(
            String id,
            String eventId,
            String eventType,
            String orderId,
            String payloadHash,
            BigDecimal amount,
            String outcome,
            Instant processedAt
    ) {
        this.id = id;
        this.eventId = eventId;
        this.eventType = eventType;
        this.orderId = orderId;
        this.payloadHash = payloadHash;
        this.amount = amount;
        this.outcome = outcome;
        this.processedAt = processedAt;
    }

    public String getId() { return id; }
    public String getEventId() { return eventId; }
    public String getEventType() { return eventType; }
    public String getOrderId() { return orderId; }
    public String getOutcome() { return outcome; }
    public Instant getProcessedAt() { return processedAt; }
}
