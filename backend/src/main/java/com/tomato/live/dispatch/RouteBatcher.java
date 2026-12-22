package com.tomato.live.dispatch;

import com.tomato.live.common.GeoUtils;
import com.tomato.live.order.Order;
import com.tomato.live.order.OrderStatus;
import org.springframework.stereotype.Component;

import java.util.OptionalDouble;

/**
 * Bonus #1: Evaluates whether a second READY order can be safely batched onto
 * the route of a rider currently carrying 1 active order (max_capacity >= 2).
 */
@Component
public class RouteBatcher {

    /**
     * Returns the extra detour in km if batching is acceptable, or empty if rejected.
     */
    public OptionalDouble evaluateDetourKm(
            double riderLat,
            double riderLng,
            Order existing,
            Order candidate,
            double maxPickupGapKm,
            double maxDetourKm
    ) {
        double pickupGapKm = GeoUtils.haversineKm(
                existing.getPickupLat(), existing.getPickupLng(),
                candidate.getPickupLat(), candidate.getPickupLng()
        );
        if (pickupGapKm > maxPickupGapKm) {
            return OptionalDouble.empty();
        }

        double baselineKm;
        double bestBatchedKm;

        if (existing.getStatus() == OrderStatus.PICKED_UP) {
            // Rider already has existing food: compare rider->drop1 vs picking up candidate first
            baselineKm = GeoUtils.haversineKm(riderLat, riderLng, existing.getDropLat(), existing.getDropLng());
            double optA = GeoUtils.haversineKm(riderLat, riderLng, candidate.getPickupLat(), candidate.getPickupLng())
                    + GeoUtils.haversineKm(candidate.getPickupLat(), candidate.getPickupLng(), existing.getDropLat(), existing.getDropLng())
                    + GeoUtils.haversineKm(existing.getDropLat(), existing.getDropLng(), candidate.getDropLat(), candidate.getDropLng());
            double optB = GeoUtils.haversineKm(riderLat, riderLng, candidate.getPickupLat(), candidate.getPickupLng())
                    + GeoUtils.haversineKm(candidate.getPickupLat(), candidate.getPickupLng(), candidate.getDropLat(), candidate.getDropLng())
                    + GeoUtils.haversineKm(candidate.getDropLat(), candidate.getDropLng(), existing.getDropLat(), existing.getDropLng());
            bestBatchedKm = Math.min(optA, optB);
        } else {
            // Rider has not picked up existing food yet: compare rider->p1->d1 vs picking up both
            baselineKm = GeoUtils.haversineKm(riderLat, riderLng, existing.getPickupLat(), existing.getPickupLng())
                    + GeoUtils.haversineKm(existing.getPickupLat(), existing.getPickupLng(), existing.getDropLat(), existing.getDropLng());
            double bothPickups = GeoUtils.haversineKm(riderLat, riderLng, existing.getPickupLat(), existing.getPickupLng())
                    + pickupGapKm;
            double drop1Then2 = GeoUtils.haversineKm(candidate.getPickupLat(), candidate.getPickupLng(), existing.getDropLat(), existing.getDropLng())
                    + GeoUtils.haversineKm(existing.getDropLat(), existing.getDropLng(), candidate.getDropLat(), candidate.getDropLng());
            double drop2Then1 = GeoUtils.haversineKm(candidate.getPickupLat(), candidate.getPickupLng(), candidate.getDropLat(), candidate.getDropLng())
                    + GeoUtils.haversineKm(candidate.getDropLat(), candidate.getDropLng(), existing.getDropLat(), existing.getDropLng());
            bestBatchedKm = bothPickups + Math.min(drop1Then2, drop2Then1);
        }

        double candidateStandaloneKm = GeoUtils.haversineKm(
                candidate.getPickupLat(), candidate.getPickupLng(),
                candidate.getDropLat(), candidate.getDropLng()
        );
        // Extra distance added beyond serving the existing order alone (minus the candidate's own drop leg baseline)
        double addedDetourKm = Math.max(0.0, bestBatchedKm - baselineKm - candidateStandaloneKm * 0.5);
        if (addedDetourKm <= maxDetourKm) {
            return OptionalDouble.of(Math.round(addedDetourKm * 100.0) / 100.0);
        }
        return OptionalDouble.empty();
    }
}
