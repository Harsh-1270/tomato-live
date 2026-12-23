package com.tomato.live.support;

import com.tomato.live.location.LocationStore;
import com.tomato.live.order.Order;
import com.tomato.live.tracking.EtaCalculator;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;

import static org.junit.jupiter.api.Assertions.*;

class DelayClassifierTest {

    private final DelayClassifier classifier = new DelayClassifier();

    private Order orderAt(Instant placedAt) {
        return new Order("ord_1", "cus_1", "rst_1", new BigDecimal("250.00"), "[]",
                12.9716, 77.5946, 12.9900, 77.6100, 10, null, placedAt);
    }

    @Test
    void classifiesPaymentPendingKitchenDelayAndOfferTimeouts() {
        Instant now = Instant.parse("2026-12-22T12:00:00Z");

        Order unpaid = orderAt(now.minus(Duration.ofMinutes(5)));
        assertEquals(DelayReason.PAYMENT_PENDING,
                classifier.classify(unpaid, null, 0, null, null, now).reason());

        Order cookingLate = orderAt(now.minus(Duration.ofMinutes(25)));
        cookingLate.markAccepted(now.minus(Duration.ofMinutes(20)));
        assertEquals(DelayReason.KITCHEN_DELAY,
                classifier.classify(cookingLate, null, 0, null, null, now).reason());

        Order retrying = orderAt(now.minus(Duration.ofMinutes(12)));
        retrying.markAccepted(now.minus(Duration.ofMinutes(10)));
        retrying.markReady(now.minus(Duration.ofMinutes(2)));
        assertEquals(DelayReason.OFFER_TIMEOUT_RETRY,
                classifier.classify(retrying, null, 2, null, null, now).reason());
    }

    @Test
    void classifiesStaleGpsAndSlowTransit() {
        Instant now = Instant.parse("2026-12-22T12:00:00Z");

        Order transit = orderAt(now.minus(Duration.ofMinutes(20)));
        transit.markAccepted(now.minus(Duration.ofMinutes(18)));
        transit.markReady(now.minus(Duration.ofMinutes(10)));
        transit.setAssignedRiderId("rid_1");
        transit.markPickedUp(now.minus(Duration.ofMinutes(5)));

        var staleLoc = new LocationStore.RiderLocation("rid_1", 12.98, 77.60, 0.0, 5.0, now.minusSeconds(65).toEpochMilli());
        assertEquals(DelayReason.RIDER_GPS_STALE,
                classifier.classify(transit, null, 0, staleLoc, new EtaCalculator.EtaEstimate(300, 5, 1.5), now).reason());

        var slowLoc = new LocationStore.RiderLocation("rid_1", 12.98, 77.60, 0.0, 1.5, now.minusSeconds(3).toEpochMilli());
        assertEquals(DelayReason.SLOW_TRANSIT,
                classifier.classify(transit, null, 0, slowLoc, new EtaCalculator.EtaEstimate(600, 10, 1.5), now).reason());
    }
}
