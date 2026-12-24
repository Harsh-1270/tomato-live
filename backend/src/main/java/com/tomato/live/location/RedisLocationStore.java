package com.tomato.live.location;

import com.tomato.live.common.GeoUtils;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.dao.DataAccessException;
import org.springframework.data.geo.*;
import org.springframework.data.redis.connection.RedisGeoCommands;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.util.*;

/**
 * Production Redis 7 GEO location store.
 * Every 5-second rider ping executes in a single pipelined round-trip with ZERO MySQL writes.
 */
@Component
@ConditionalOnProperty(prefix = "app.redis", name = "enabled", havingValue = "true", matchIfMissing = true)
public class RedisLocationStore implements LocationStore {

    public static final String GEO_KEY = "riders:geo";
    public static final String LAST_SEEN_KEY = "riders:last_seen";
    public static final String DIRTY_KEY = "riders:dirty";

    private static String metaKey(String riderId) {
        return "rider:" + riderId + ":meta";
    }

    private static String activeOrdersKey(String riderId) {
        return "rider:" + riderId + ":active_orders";
    }

    private final StringRedisTemplate redis;

    public RedisLocationStore(StringRedisTemplate redis) {
        this.redis = redis;
    }

    @Override
    public void recordPing(String riderId, double lat, double lng, Double heading, Double speedMps, long nowMs) {
        byte[] geoKey = bytes(GEO_KEY);
        byte[] lastSeenKey = bytes(LAST_SEEN_KEY);
        byte[] dirtyKey = bytes(DIRTY_KEY);
        byte[] metaKey = bytes(metaKey(riderId));
        byte[] riderBytes = bytes(riderId);

        Map<byte[], byte[]> meta = new HashMap<>(6);
        meta.put(bytes("lat"), bytes(Double.toString(lat)));
        meta.put(bytes("lng"), bytes(Double.toString(lng)));
        meta.put(bytes("updated_at"), bytes(Long.toString(nowMs)));
        if (heading != null) {
            meta.put(bytes("heading"), bytes(Double.toString(heading)));
        }
        if (speedMps != null) {
            meta.put(bytes("speed_mps"), bytes(Double.toString(speedMps)));
        }

        // Single pipelined write: GEOADD (lng, lat order!) + ZADD last_seen + HMSET meta + SADD dirty
        redis.executePipelined((RedisCallback<Object>) conn -> {
            conn.geoCommands().geoAdd(geoKey, new Point(lng, lat), riderBytes);
            conn.zSetCommands().zAdd(lastSeenKey, (double) nowMs, riderBytes);
            conn.hashCommands().hMSet(metaKey, meta);
            conn.setCommands().sAdd(dirtyKey, riderBytes);
            return null;
        });
    }

    @Override
    public List<NearbyRider> findNearbyOnline(double lat, double lng, double radiusKm, int limit, long minLastSeenMs) {
        GeoResults<RedisGeoCommands.GeoLocation<String>> results = redis.opsForGeo().radius(
                GEO_KEY,
                new Circle(new Point(lng, lat), new Distance(radiusKm, Metrics.KILOMETERS)),
                RedisGeoCommands.GeoRadiusCommandArgs.newGeoRadiusArgs()
                        .includeDistance()
                        .includeCoordinates()
                        .sortAscending()
                        .limit(Math.max(limit * 2L, 20L))
        );
        if (results == null || results.getContent().isEmpty()) {
            return List.of();
        }

        List<GeoResult<RedisGeoCommands.GeoLocation<String>>> content = results.getContent();
        List<String> riderIds = content.stream().map(r -> r.getContent().getName()).toList();

        // Pipeline ZSCORE + HMGET speed_mps for instant query-time 60s offline filtering
        List<Object> metaResults = redis.executePipelined((RedisCallback<Object>) conn -> {
            byte[] lastSeenKey = bytes(LAST_SEEN_KEY);
            byte[] speedField = bytes("speed_mps");
            for (String riderId : riderIds) {
                conn.zSetCommands().zScore(lastSeenKey, bytes(riderId));
                conn.hashCommands().hGet(bytes(metaKey(riderId)), speedField);
            }
            return null;
        });

        List<NearbyRider> online = new ArrayList<>(Math.min(limit, content.size()));
        for (int i = 0; i < content.size() && online.size() < limit; i++) {
            Object rawScore = metaResults.get(i * 2);
            if (!(rawScore instanceof Number scoreNum)) {
                continue;
            }
            long lastSeenMs = scoreNum.longValue();
            if (lastSeenMs < minLastSeenMs) {
                continue;
            }
            var item = content.get(i);
            Point point = item.getContent().getPoint();
            double riderLat = point != null ? point.getY() : lat;
            double riderLng = point != null ? point.getX() : lng;
            double distKm = item.getDistance() != null
                    ? item.getDistance().getValue()
                    : GeoUtils.haversineKm(lat, lng, riderLat, riderLng);

            Double speedMps = parseDouble(metaResults.get(i * 2 + 1));
            online.add(new NearbyRider(riderIds.get(i), distKm, riderLat, riderLng, speedMps, lastSeenMs));
        }
        return online;
    }

    @Override
    public Optional<RiderLocation> getRiderLocation(String riderId) {
        Map<Object, Object> entries = redis.opsForHash().entries(metaKey(riderId));
        if (entries.isEmpty()) {
            return Optional.empty();
        }
        try {
            double lat = Double.parseDouble(String.valueOf(entries.get("lat")));
            double lng = Double.parseDouble(String.valueOf(entries.get("lng")));
            long updatedAt = Long.parseLong(String.valueOf(entries.get("updated_at")));
            Double heading = entries.containsKey("heading") ? Double.parseDouble(String.valueOf(entries.get("heading"))) : null;
            Double speedMps = entries.containsKey("speed_mps") ? Double.parseDouble(String.valueOf(entries.get("speed_mps"))) : null;
            return Optional.of(new RiderLocation(riderId, lat, lng, heading, speedMps, updatedAt));
        } catch (NumberFormatException ex) {
            return Optional.empty();
        }
    }

    @Override
    public List<RiderLocation> getAllOnlineLocations(long minLastSeenMs) {
        Set<String> ids = redis.opsForZSet().rangeByScore(LAST_SEEN_KEY, minLastSeenMs, Double.POSITIVE_INFINITY);
        if (ids == null || ids.isEmpty()) {
            return List.of();
        }
        List<String> idList = new ArrayList<>(ids);
        List<Object> pipe = redis.executePipelined((RedisCallback<Object>) conn -> {
            for (String id : idList) {
                conn.hashCommands().hGetAll(bytes(metaKey(id)));
            }
            return null;
        });
        List<RiderLocation> out = new ArrayList<>(idList.size());
        for (int i = 0; i < idList.size(); i++) {
            Object raw = pipe.get(i);
            if (!(raw instanceof Map<?, ?> map) || map.isEmpty()) {
                continue;
            }
            try {
                double lat = Double.parseDouble(asString(map.get("lat")));
                double lng = Double.parseDouble(asString(map.get("lng")));
                long updatedAt = Long.parseLong(asString(map.get("updated_at")));
                if (updatedAt < minLastSeenMs) {
                    continue;
                }
                Double heading = map.containsKey("heading") ? Double.parseDouble(asString(map.get("heading"))) : null;
                Double speedMps = map.containsKey("speed_mps") ? Double.parseDouble(asString(map.get("speed_mps"))) : null;
                out.add(new RiderLocation(idList.get(i), lat, lng, heading, speedMps, updatedAt));
            } catch (Exception ignored) {
                // Skip malformed entry
            }
        }
        return out;
    }

    @Override
    public List<String> evictOfflineRiders(long cutoffMs) {
        Set<String> stale = redis.opsForZSet().rangeByScore(LAST_SEEN_KEY, Double.NEGATIVE_INFINITY, (double) cutoffMs);
        if (stale == null || stale.isEmpty()) {
            return List.of();
        }
        String[] members = stale.toArray(new String[0]);
        redis.opsForGeo().remove(GEO_KEY, members);
        redis.opsForZSet().remove(LAST_SEEN_KEY, (Object[]) members);
        return new ArrayList<>(stale);
    }

    @Override
    public Set<String> drainDirtyRiderIds() {
        List<String> popped = redis.opsForSet().pop(DIRTY_KEY, 1000);
        if (popped == null || popped.isEmpty()) {
            return Set.of();
        }
        return new HashSet<>(popped);
    }

    @Override
    public void addActiveOrder(String riderId, String orderId) {
        redis.opsForSet().add(activeOrdersKey(riderId), orderId);
    }

    @Override
    public void removeActiveOrder(String riderId, String orderId) {
        redis.opsForSet().remove(activeOrdersKey(riderId), orderId);
    }

    @Override
    public Set<String> getActiveOrders(String riderId) {
        Set<String> members = redis.opsForSet().members(activeOrdersKey(riderId));
        return members == null ? Set.of() : members;
    }

    private static byte[] bytes(String s) {
        return s.getBytes(StandardCharsets.UTF_8);
    }

    private static Double parseDouble(Object raw) {
        if (raw == null) return null;
        try {
            return Double.parseDouble(asString(raw));
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private static String asString(Object raw) {
        if (raw instanceof byte[] b) {
            return new String(b, StandardCharsets.UTF_8);
        }
        return String.valueOf(raw);
    }
}
