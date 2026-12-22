package com.tomato.live.dispatch;

import com.tomato.live.order.Order;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.OptionalDouble;

import static org.junit.jupiter.api.Assertions.*;

class RouteBatcherTest {

    private final RouteBatcher batcher = new RouteBatcher();

    private Order order(String id, double pLat, double pLng, double dLat, double dLng) {
        return new Order(id, "cus_1", "rst_1", new BigDecimal("200.00"), "[]",
                pLat, pLng, dLat, dLng, 10, null, Instant.now());
    }

    @Test
    void acceptsNearbyAlignedOrders() {
        Order existing = order("ord_1", 12.9716, 77.5946, 12.9850, 77.6050);
        existing.markAccepted(Instant.now());
        existing.markReady(Instant.now());

        // Candidate restaurant ~300m away, drop along same NE direction
        Order candidate = order("ord_2", 12.9735, 77.5960, 12.9870, 77.6070);

        OptionalDouble detour = batcher.evaluateDetourKm(12.9700, 77.5935, existing, candidate, 1.5, 2.0);
        assertTrue(detour.isPresent());
        assertTrue(detour.getAsDouble() <= 2.0);
    }

    @Test
    void rejectsWhenPickupsAreTooFarApart() {
        Order existing = order("ord_1", 12.9716, 77.5946, 12.9850, 77.6050);
        existing.markAccepted(Instant.now());
        existing.markReady(Instant.now());

        // Candidate restaurant ~5 km away
        Order candidate = order("ord_2", 13.0160, 77.5946, 13.0200, 77.6000);

        assertTrue(batcher.evaluateDetourKm(12.9700, 77.5935, existing, candidate, 1.5, 2.0).isEmpty());
    }

    @Test
    void evaluatesAlreadyPickedUpOrderAndRejectsOppositeDirectionDetour() {
        Order existing = order("ord_1", 12.9716, 77.5946, 13.0100, 77.6300);
        existing.markAccepted(Instant.now());
        existing.markReady(Instant.now());
        existing.markPickedUp(Instant.now());

        // Same pickup area, but drop is far in the opposite SW direction -> big detour
        Order candidate = order("ord_2", 12.9720, 77.5950, 12.9100, 77.5300);

        assertTrue(batcher.evaluateDetourKm(12.9750, 77.5980, existing, candidate, 1.5, 2.0).isEmpty());
    }
}
