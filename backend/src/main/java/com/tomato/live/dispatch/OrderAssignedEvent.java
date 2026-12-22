package com.tomato.live.dispatch;

import java.time.Instant;

public record OrderAssignedEvent(
        String orderId,
        String riderId,
        String offerId,
        boolean batched,
        String batchWithOrderId,
        Double detourKm,
        Instant assignedAt
) {}
