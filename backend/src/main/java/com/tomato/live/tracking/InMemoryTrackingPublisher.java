package com.tomato.live.tracking;

import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

/**
 * Direct in-process tracking fanout strictly for local 'test' profile runs without Redis.
 */
@Component
@Profile("test")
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
