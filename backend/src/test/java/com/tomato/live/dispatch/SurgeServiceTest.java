package com.tomato.live.dispatch;

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class SurgeServiceTest {

    @Test
    void surgeMultiplierClampsBetweenOneAndTwoPointFive() {
        assertEquals(1.0, SurgeService.computeMultiplier(0.0));
        assertEquals(1.0, SurgeService.computeMultiplier(1.2));
        assertTrue(SurgeService.computeMultiplier(3.2) > 1.4);
        assertEquals(2.5, SurgeService.computeMultiplier(20.0));
    }

    @Test
    void penalizesDrainingLastRiderFromSurgingOtherCell() {
        SurgeService.SurgeSnapshot snap = new SurgeService.SurgeSnapshot(
                Map.of(
                        "cellA", new SurgeService.SurgeCell("cellA", 12.97, 77.59, 6, 1, 6.0, 2.2),
                        "cellB", new SurgeService.SurgeCell("cellB", 12.99, 77.65, 2, 1, 2.0, 1.2)
                ),
                8, 2
        );
        assertEquals(1.5, SurgeService.drainPenaltyKm("cellB", "cellA", snap));
        assertEquals(0.0, SurgeService.drainPenaltyKm("cellA", "cellA", snap));
        assertEquals(0.0, SurgeService.drainPenaltyKm("cellA", "cellB", snap));
    }
}
