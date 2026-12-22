package com.tomato.live.location;

import java.time.Instant;
import java.util.Set;

/**
 * Published after every rider GPS ping so Day 3's tracking/SSE module
 * can push live location & ETA updates without coupling location to SSE.
 */
public record RiderLocationUpdatedEvent(
        String riderId,
        double lat,
        double lng,
        Double heading,
        Double speedMps,
        Instant recordedAt,
        Set<String> activeOrderIds
) {}
