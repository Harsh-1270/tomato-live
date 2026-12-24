package com.tomato.live.location;

import com.tomato.live.common.GeoUtils;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * In-memory LocationStore used only when app.redis.enabled=false (e.g., unit tests
 * or local Windows preview without Redis). Semantics mirror RedisLocationStore 1:1.
 */
@Component
@ConditionalOnProperty(prefix = "app.redis", name = "enabled", havingValue = "false")
public class InMemoryLocationStore implements LocationStore {

    private final ConcurrentHashMap<String, RiderLocation> locations = new ConcurrentHashMap<>();
    private final Set<String> dirty = ConcurrentHashMap.newKeySet();
    private final ConcurrentHashMap<String, Set<String>> activeOrders = new ConcurrentHashMap<>();

    @Override
    public void recordPing(String riderId, double lat, double lng, Double heading, Double speedMps, long nowMs) {
        locations.put(riderId, new RiderLocation(riderId, lat, lng, heading, speedMps, nowMs));
        dirty.add(riderId);
    }

    @Override
    public List<NearbyRider> findNearbyOnline(double lat, double lng, double radiusKm, int limit, long minLastSeenMs) {
        return locations.values().stream()
                .filter(loc -> loc.lastSeenMs() >= minLastSeenMs)
                .map(loc -> new NearbyRider(
                        loc.riderId(),
                        GeoUtils.haversineKm(lat, lng, loc.lat(), loc.lng()),
                        loc.lat(),
                        loc.lng(),
                        loc.speedMps(),
                        loc.lastSeenMs()
                ))
                .filter(nr -> nr.distanceKm() <= radiusKm)
                .sorted(Comparator.comparingDouble(NearbyRider::distanceKm))
                .limit(limit)
                .toList();
    }

    @Override
    public Optional<RiderLocation> getRiderLocation(String riderId) {
        return Optional.ofNullable(locations.get(riderId));
    }

    @Override
    public List<RiderLocation> getAllOnlineLocations(long minLastSeenMs) {
        return locations.values().stream()
                .filter(loc -> loc.lastSeenMs() >= minLastSeenMs)
                .toList();
    }

    @Override
    public List<String> evictOfflineRiders(long cutoffMs) {
        List<String> evicted = new ArrayList<>();
        locations.entrySet().removeIf(entry -> {
            if (entry.getValue().lastSeenMs() <= cutoffMs) {
                evicted.add(entry.getKey());
                return true;
            }
            return false;
        });
        return evicted;
    }

    @Override
    public Set<String> drainDirtyRiderIds() {
        Set<String> snapshot = new HashSet<>(dirty);
        dirty.removeAll(snapshot);
        return snapshot;
    }

    @Override
    public void addActiveOrder(String riderId, String orderId) {
        activeOrders.computeIfAbsent(riderId, k -> ConcurrentHashMap.newKeySet()).add(orderId);
    }

    @Override
    public void removeActiveOrder(String riderId, String orderId) {
        Set<String> set = activeOrders.get(riderId);
        if (set != null) {
            set.remove(orderId);
        }
    }

    @Override
    public Set<String> getActiveOrders(String riderId) {
        Set<String> set = activeOrders.get(riderId);
        return set == null ? Set.of() : Set.copyOf(set);
    }

    public void reset() {
        locations.clear();
        dirty.clear();
        activeOrders.clear();
    }
}
