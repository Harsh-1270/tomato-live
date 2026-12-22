package com.tomato.live.location;

import com.tomato.live.common.AppProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * Background maintenance for the hot location store:
 *  1) Offline sweeper: removes riders silent > 60s from Redis GEO and marks is_online=false in MySQL.
 *  2) Batch flusher: persists dirty rider GPS snapshots to MySQL every ~20s in a single batchUpdate.
 */
@Component
public class LocationMaintenanceScheduler {

    private static final Logger log = LoggerFactory.getLogger(LocationMaintenanceScheduler.class);

    private final LocationStore locationStore;
    private final JdbcTemplate jdbcTemplate;
    private final AppProperties properties;
    private final Clock clock;

    public LocationMaintenanceScheduler(
            LocationStore locationStore,
            JdbcTemplate jdbcTemplate,
            AppProperties properties,
            Clock clock
    ) {
        this.locationStore = locationStore;
        this.jdbcTemplate = jdbcTemplate;
        this.properties = properties;
        this.clock = clock;
    }

    @Scheduled(fixedDelayString = "${app.location.sweep-interval-ms:10000}")
    public int sweepOfflineRiders() {
        long nowMs = clock.millis();
        long cutoffMs = nowMs - (properties.location().offlineThresholdSeconds() * 1000L);
        List<String> evicted = locationStore.evictOfflineRiders(cutoffMs);
        if (evicted.isEmpty()) {
            return 0;
        }
        Timestamp nowTs = Timestamp.from(Instant.ofEpochMilli(nowMs));
        List<Object[]> params = evicted.stream()
                .map(id -> new Object[]{nowTs, id})
                .toList();
        jdbcTemplate.batchUpdate("UPDATE riders SET is_online = FALSE, updated_at = ? WHERE id = ?", params);
        log.info("Evicted {} silent rider(s) (> {}s)", evicted.size(), properties.location().offlineThresholdSeconds());
        return evicted.size();
    }

    @Scheduled(fixedDelayString = "${app.location.flush-interval-ms:20000}")
    public int flushDirtyLocations() {
        Set<String> dirtyIds = locationStore.drainDirtyRiderIds();
        if (dirtyIds.isEmpty()) {
            return 0;
        }
        long nowMs = clock.millis();
        long minOnlineMs = nowMs - (properties.location().offlineThresholdSeconds() * 1000L);
        Timestamp nowTs = Timestamp.from(Instant.ofEpochMilli(nowMs));

        List<Object[]> batchArgs = new ArrayList<>(dirtyIds.size());
        for (String riderId : dirtyIds) {
            locationStore.getRiderLocation(riderId).ifPresent(loc -> {
                boolean online = loc.lastSeenMs() >= minOnlineMs;
                batchArgs.add(new Object[]{
                        loc.lat(), loc.lng(), Timestamp.from(Instant.ofEpochMilli(loc.lastSeenMs())),
                        online, nowTs, riderId
                });
            });
        }
        if (batchArgs.isEmpty()) {
            return 0;
        }
        jdbcTemplate.batchUpdate(
                "UPDATE riders SET last_lat = ?, last_lng = ?, last_seen_at = ?, is_online = ?, updated_at = ? WHERE id = ?",
                batchArgs
        );
        return batchArgs.size();
    }
}
