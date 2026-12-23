package com.tomato.live.tracking;

import com.tomato.live.location.LocationStore;
import com.tomato.live.order.Order;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;

import static org.junit.jupiter.api.Assertions.*;

class EtaCalculatorTest {

    private final EtaCalculator calculator = new EtaCalculator();

    private Order sampleOrder() {
        return new Order("ord_1", "cus_1", "rst_1", new BigDecimal("250.00"), "[]",
                12.9716, 77.5946, 12.9900, 77.6100, 10, null, Instant.parse("2026-12-22T10:00:00Z"));
    }

    @Test
    void returnsZeroForTerminalOrders() {
        Order o = sampleOrder();
        o.markAccepted(Instant.parse("2026-12-22T10:01:00Z"));
        o.markReady(Instant.parse("2026-12-22T10:05:00Z"));
        o.markPickedUp(Instant.parse("2026-12-22T10:08:00Z"));
        o.markDelivered(Instant.parse("2026-12-22T10:18:00Z"));

        EtaCalculator.EtaEstimate eta = calculator.estimate(o, null, Instant.parse("2026-12-22T10:20:00Z"));
        assertEquals(0, eta.etaSeconds());
        assertEquals(0, eta.etaMinutes());
    }

    @Test
    void etaShrinksAsRiderApproachesDrop() {
        Order o = sampleOrder();
        o.markAccepted(Instant.parse("2026-12-22T10:01:00Z"));
        o.markReady(Instant.parse("2026-12-22T10:05:00Z"));
        o.setAssignedRiderId("rid_1");
        o.markPickedUp(Instant.parse("2026-12-22T10:08:00Z"));

        var far = new LocationStore.RiderLocation("rid_1", 12.9716, 77.5946, 0.0, 6.0, 0L);
        var close = new LocationStore.RiderLocation("rid_1", 12.9890, 77.6090, 0.0, 6.0, 0L);
        Instant now = Instant.parse("2026-12-22T10:10:00Z");

        assertTrue(calculator.estimate(o, close, now).etaSeconds() < calculator.estimate(o, far, now).etaSeconds());
    }

    @Test
    void clampsUnrealisticSpeedsAndHandlesNull() {
        assertEquals(22.0, EtaCalculator.resolveSpeedKmh(null));
        assertEquals(22.0, EtaCalculator.resolveSpeedKmh(0.0));
        assertEquals(10.0, EtaCalculator.resolveSpeedKmh(1.0));
        assertEquals(45.0, EtaCalculator.resolveSpeedKmh(30.0));
    }
}
