package com.tomato.live.order;

import java.time.Instant;

public record OrderStatusChangedEvent(
        String orderId,
        OrderStatus fromStatus,
        OrderStatus toStatus,
        String assignedRiderId,
        Instant changedAt
) {}
