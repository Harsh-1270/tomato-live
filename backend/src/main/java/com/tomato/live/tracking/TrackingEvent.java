package com.tomato.live.tracking;

import java.time.Instant;

public record TrackingEvent(
        String type,
        String orderId,
        String status,
        String riderId,
        Double lat,
        Double lng,
        Double heading,
        Double speedMps,
        Integer etaSeconds,
        Integer etaMinutes,
        Double distanceRemainingKm,
        Boolean batched,
        String batchWithOrderId,
        Instant timestamp
) {}
