package com.tomato.live.location;

import java.util.List;
import java.util.Optional;
import java.util.Set;

public interface LocationStore {

    record RiderLocation(
            String riderId,
            double lat,
            double lng,
            Double heading,
            Double speedMps,
            long lastSeenMs
    ) {}

    record NearbyRider(
            String riderId,
            double distanceKm,
            double lat,
            double lng,
            Double speedMps,
            long lastSeenMs
    ) {}

    void recordPing(String riderId, double lat, double lng, Double heading, Double speedMps, long nowMs);

    List<NearbyRider> findNearbyOnline(double lat, double lng, double radiusKm, int limit, long minLastSeenMs);

    Optional<RiderLocation> getRiderLocation(String riderId);

    List<RiderLocation> getAllOnlineLocations(long minLastSeenMs);

    List<String> evictOfflineRiders(long cutoffMs);

    Set<String> drainDirtyRiderIds();

    void addActiveOrder(String riderId, String orderId);

    void removeActiveOrder(String riderId, String orderId);

    Set<String> getActiveOrders(String riderId);
}
