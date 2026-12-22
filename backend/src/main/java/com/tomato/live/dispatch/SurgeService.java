package com.tomato.live.dispatch;

import com.tomato.live.auth.Rider;
import com.tomato.live.auth.RiderRepository;
import com.tomato.live.common.AppProperties;
import com.tomato.live.common.Geohash;
import com.tomato.live.location.LocationStore;
import com.tomato.live.order.Order;
import com.tomato.live.order.OrderRepository;
import com.tomato.live.order.OrderStatus;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.util.*;
import java.util.stream.Collectors;

/**
 * Bonus #2: Computes live surge multiplier per Geohash-5 (~4.9x4.9 km) city cell
 * from real waiting READY orders and online riders with available capacity.
 */
@Service
public class SurgeService {

    public static final int GEOHASH_PRECISION = 5;

    public record SurgeCell(
            String cell,
            double centerLat,
            double centerLng,
            int waitingOrders,
            int availableRiders,
            double surgeRatio,
            double surgeMultiplier
    ) {}

    public record SurgeSnapshot(
            Map<String, SurgeCell> cells,
            int totalWaitingOrders,
            int totalAvailableRiders
    ) {}

    private final OrderRepository orderRepository;
    private final RiderRepository riderRepository;
    private final LocationStore locationStore;
    private final AppProperties properties;
    private final Clock clock;

    public SurgeService(
            OrderRepository orderRepository,
            RiderRepository riderRepository,
            LocationStore locationStore,
            AppProperties properties,
            Clock clock
    ) {
        this.orderRepository = orderRepository;
        this.riderRepository = riderRepository;
        this.locationStore = locationStore;
        this.properties = properties;
        this.clock = clock;
    }

    public SurgeSnapshot computeSnapshot() {
        long minLastSeenMs = clock.millis() - (properties.location().offlineThresholdSeconds() * 1000L);

        List<Order> waitingOrders = orderRepository.findByStatusAndAssignedRiderIdIsNull(OrderStatus.READY);
        List<LocationStore.RiderLocation> onlineLocations = locationStore.getAllOnlineLocations(minLastSeenMs);

        Map<String, Integer> waitingByCell = new HashMap<>();
        for (Order o : waitingOrders) {
            String cell = Geohash.encode(o.getPickupLat(), o.getPickupLng(), GEOHASH_PRECISION);
            waitingByCell.merge(cell, 1, Integer::sum);
        }

        Map<String, Integer> freeRidersByCell = new HashMap<>();
        if (!onlineLocations.isEmpty()) {
            List<String> onlineIds = onlineLocations.stream().map(LocationStore.RiderLocation::riderId).toList();
            Map<String, Rider> riderMap = riderRepository.findByIdIn(onlineIds).stream()
                    .collect(Collectors.toMap(Rider::getId, r -> r));
            for (LocationStore.RiderLocation loc : onlineLocations) {
                Rider rider = riderMap.get(loc.riderId());
                if (rider != null && rider.getActiveOrders() < rider.getMaxCapacity()) {
                    String cell = Geohash.encode(loc.lat(), loc.lng(), GEOHASH_PRECISION);
                    freeRidersByCell.merge(cell, 1, Integer::sum);
                }
            }
        }

        Set<String> allCells = new TreeSet<>();
        allCells.addAll(waitingByCell.keySet());
        allCells.addAll(freeRidersByCell.keySet());

        Map<String, SurgeCell> result = new LinkedHashMap<>();
        int totalWaiting = 0;
        int totalFree = 0;
        for (String cell : allCells) {
            int waiting = waitingByCell.getOrDefault(cell, 0);
            int free = freeRidersByCell.getOrDefault(cell, 0);
            totalWaiting += waiting;
            totalFree += free;
            double ratio = waiting == 0 ? 0.0 : ((double) waiting) / Math.max(free, 1);
            double multiplier = computeMultiplier(ratio);
            double[] center = Geohash.decodeCenter(cell);
            result.put(cell, new SurgeCell(
                    cell,
                    center[0],
                    center[1],
                    waiting,
                    free,
                    round2(ratio),
                    round2(multiplier)
            ));
        }

        return new SurgeSnapshot(result, totalWaiting, totalFree);
    }

    public static double computeMultiplier(double demandSupplyRatio) {
        double raw = 1.0 + 0.25 * Math.max(0.0, demandSupplyRatio - 1.2);
        return Math.min(2.5, Math.max(1.0, raw));
    }

    /**
     * Converts surge multiplier into a dispatch priority bonus (higher = dispatched first).
     */
    public static int priorityFor(double surgeMultiplier, long waitSeconds) {
        int surgePoints = (int) Math.round((surgeMultiplier - 1.0) * 100.0);
        int agePoints = (int) Math.min(120, Math.max(0, waitSeconds));
        return surgePoints + agePoints;
    }

    /**
     * Avoids pulling the very last available rider out of a different high-surge cell.
     */
    public static double drainPenaltyKm(String orderCell, String riderCell, SurgeSnapshot snapshot) {
        if (orderCell.equals(riderCell)) {
            return 0.0;
        }
        SurgeCell cell = snapshot.cells().get(riderCell);
        if (cell != null && cell.surgeMultiplier() >= 1.5 && cell.availableRiders() <= 1) {
            return 1.5;
        }
        return 0.0;
    }

    private static double round2(double v) {
        return Math.round(v * 100.0) / 100.0;
    }
}
