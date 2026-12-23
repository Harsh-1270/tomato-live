package com.tomato.live.tracking;

import com.tomato.live.common.GeoUtils;
import com.tomato.live.location.LocationStore;
import com.tomato.live.order.Order;
import com.tomato.live.order.OrderStatus;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;

/**
 * Pure, phase-aware dynamic ETA calculator.
 * Applies a 1.35x city road-network factor and clamps rider speed to [10, 45] km/h
 * (falling back to 22 km/h city average when ping speed is unavailable or stationary).
 */
@Component
public class EtaCalculator {

    private static final double ROAD_FACTOR = 1.35;
    private static final double DEFAULT_SPEED_KMH = 22.0;
    private static final double MIN_SPEED_KMH = 10.0;
    private static final double MAX_SPEED_KMH = 45.0;
    private static final int DISPATCH_WAIT_SECONDS = 60;
    private static final int PICKUP_BUFFER_SECONDS = 60;
    private static final int MIN_PREP_REMAINING_SECONDS = 60;

    public record EtaEstimate(int etaSeconds, int etaMinutes, double distanceRemainingKm) {}

    public EtaEstimate estimate(Order order, LocationStore.RiderLocation riderLocation, Instant now) {
        OrderStatus status = order.getStatus();
        if (status == OrderStatus.DELIVERED || status == OrderStatus.CANCELLED) {
            return new EtaEstimate(0, 0, 0.0);
        }

        double speedKmh = resolveSpeedKmh(riderLocation != null ? riderLocation.speedMps() : null);
        double pickupToDropKm = roadKm(order.getPickupLat(), order.getPickupLng(), order.getDropLat(), order.getDropLng());
        int pickupToDropSec = travelSeconds(pickupToDropKm, speedKmh);

        double remainingKm;
        int totalSec;

        switch (status) {
            case PLACED, ACCEPTED -> {
                Instant prepAnchor = order.getAcceptedAt() != null ? order.getAcceptedAt() : order.getPlacedAt();
                long elapsedSec = Math.max(0, Duration.between(prepAnchor, now).toSeconds());
                long prepBudgetSec = order.getPrepTimeMinutes() * 60L;
                int prepRemaining = (int) Math.max(MIN_PREP_REMAINING_SECONDS, prepBudgetSec - elapsedSec);
                totalSec = prepRemaining + DISPATCH_WAIT_SECONDS + pickupToDropSec;
                remainingKm = pickupToDropKm;
            }
            case READY -> {
                if (order.getAssignedRiderId() != null && riderLocation != null) {
                    double toPickupKm = roadKm(riderLocation.lat(), riderLocation.lng(), order.getPickupLat(), order.getPickupLng());
                    totalSec = travelSeconds(toPickupKm, speedKmh) + PICKUP_BUFFER_SECONDS + pickupToDropSec;
                    remainingKm = toPickupKm + pickupToDropKm;
                } else {
                    totalSec = DISPATCH_WAIT_SECONDS + PICKUP_BUFFER_SECONDS + pickupToDropSec;
                    remainingKm = pickupToDropKm;
                }
            }
            case PICKED_UP -> {
                if (riderLocation != null) {
                    double toDropKm = roadKm(riderLocation.lat(), riderLocation.lng(), order.getDropLat(), order.getDropLng());
                    totalSec = travelSeconds(toDropKm, speedKmh);
                    remainingKm = toDropKm;
                } else {
                    totalSec = pickupToDropSec;
                    remainingKm = pickupToDropKm;
                }
            }
            default -> {
                totalSec = 0;
                remainingKm = 0.0;
            }
        }

        int minutes = Math.max(1, (int) Math.ceil(totalSec / 60.0));
        return new EtaEstimate(totalSec, minutes, round2(remainingKm));
    }

    public static double resolveSpeedKmh(Double speedMps) {
        if (speedMps == null || speedMps <= 0.5) {
            return DEFAULT_SPEED_KMH;
        }
        double kmh = speedMps * 3.6;
        return Math.max(MIN_SPEED_KMH, Math.min(MAX_SPEED_KMH, kmh));
    }

    private static double roadKm(double lat1, double lng1, double lat2, double lng2) {
        return GeoUtils.haversineKm(lat1, lng1, lat2, lng2) * ROAD_FACTOR;
    }

    private static int travelSeconds(double km, double speedKmh) {
        return Math.max(30, (int) Math.round((km / speedKmh) * 3600.0));
    }

    private static double round2(double v) {
        return Math.round(v * 100.0) / 100.0;
    }
}
