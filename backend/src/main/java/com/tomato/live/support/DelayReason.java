package com.tomato.live.support;

public enum DelayReason {
    ON_TIME,
    CANCELLED,
    PAYMENT_PENDING,
    KITCHEN_DELAY,
    NO_RIDER_AVAILABLE,
    OFFER_TIMEOUT_RETRY,
    RIDER_GPS_STALE,
    SLOW_TRANSIT
}
