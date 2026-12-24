package com.tomato.live.tracking;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * Direct in-process tracking fanout used only when app.redis.enabled=false
 * (unit tests or local Windows preview without Redis).
 */
@Component
@ConditionalOnProperty(prefix = "app.redis", name = "enabled", havingValue = "false")
public class InMemoryTrackingPublisher implements TrackingPublisher {

    private final SseRegistry sseRegistry;

    public InMemoryTrackingPublisher(SseRegistry sseRegistry) {
        this.sseRegistry = sseRegistry;
    }

    @Override
    public void publishOrderEvent(TrackingEvent event) {
        sseRegistry.sendToOrder(event.orderId(), event.type(), event);
        if ("DELIVERED".equals(event.status()) || "CANCELLED".equals(event.status())) {
            sseRegistry.completeOrder(event.orderId());
        }
    }

    @Override
    public void publishOpsEvent(TrackingEvent event) {
        sseRegistry.sendToOps(event.type(), event);
    }
}
