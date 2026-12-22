package com.tomato.live.dispatch;

import java.time.Instant;

public record OfferCreatedEvent(
        String offerId,
        String orderId,
        String riderId,
        boolean batched,
        Instant expiresAt
) {}
