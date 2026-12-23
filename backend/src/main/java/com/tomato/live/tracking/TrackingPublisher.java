package com.tomato.live.tracking;

public interface TrackingPublisher {
    void publishOrderEvent(TrackingEvent event);
    void publishOpsEvent(TrackingEvent event);
}
