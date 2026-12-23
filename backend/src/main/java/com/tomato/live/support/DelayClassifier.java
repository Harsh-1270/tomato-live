package com.tomato.live.support;

import com.tomato.live.location.LocationStore;
import com.tomato.live.order.DispatchJob;
import com.tomato.live.order.DispatchJobStatus;
import com.tomato.live.order.Order;
import com.tomato.live.order.OrderStatus;
import com.tomato.live.tracking.EtaCalculator;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;

/**
 * Pure, deterministic delay-reason classifier driven strictly by real order timestamps,
 * dispatch job/offer history, and rider GPS freshness. Powers both customer AI support
 * and the Ops delay-classification feed.
 */
@Component
public class DelayClassifier {

    public record DelayAssessment(
            DelayReason reason,
            String severity,
            String summary,
            long elapsedSeconds,
            long expiredOfferCount,
            Long riderLastPingSecondsAgo
    ) {}

    public DelayAssessment classify(
            Order order,
            DispatchJob dispatchJob,
            long expiredOfferCount,
            LocationStore.RiderLocation riderLocation,
            EtaCalculator.EtaEstimate eta,
            Instant now
    ) {
        long elapsedSeconds = Math.max(0, Duration.between(order.getPlacedAt(), now).toSeconds());
        Long lastPingAgeSec = riderLocation != null
                ? Math.max(0, (now.toEpochMilli() - riderLocation.lastSeenMs()) / 1000L)
                : null;

        OrderStatus status = order.getStatus();
        if (status == OrderStatus.CANCELLED) {
            return new DelayAssessment(DelayReason.CANCELLED, "INFO", "Order was cancelled.", elapsedSeconds, expiredOfferCount, lastPingAgeSec);
        }
        if (status == OrderStatus.DELIVERED) {
            return new DelayAssessment(DelayReason.ON_TIME, "OK", "Order has been delivered.", elapsedSeconds, expiredOfferCount, lastPingAgeSec);
        }

        if (status == OrderStatus.PLACED) {
            long waitMin = Duration.between(order.getPlacedAt(), now).toMinutes();
            if (waitMin >= 3) {
                return new DelayAssessment(
                        DelayReason.PAYMENT_PENDING,
                        waitMin >= 10 ? "CRITICAL" : "WARN",
                        "Payment has not been confirmed for " + waitMin + " minute(s).",
                        elapsedSeconds, expiredOfferCount, lastPingAgeSec
                );
            }
            return new DelayAssessment(DelayReason.ON_TIME, "OK", "Waiting for payment confirmation.", elapsedSeconds, expiredOfferCount, lastPingAgeSec);
        }

        if (status == OrderStatus.ACCEPTED) {
            Instant anchor = order.getAcceptedAt() != null ? order.getAcceptedAt() : order.getPlacedAt();
            long prepElapsedMin = Duration.between(anchor, now).toMinutes();
            long thresholdMin = Math.max(15L, order.getPrepTimeMinutes() + 5L);
            if (prepElapsedMin >= thresholdMin) {
                return new DelayAssessment(
                        DelayReason.KITCHEN_DELAY,
                        prepElapsedMin >= thresholdMin + 10 ? "CRITICAL" : "WARN",
                        "Restaurant preparation has taken " + prepElapsedMin + " min (expected ~" + order.getPrepTimeMinutes() + " min).",
                        elapsedSeconds, expiredOfferCount, lastPingAgeSec
                );
            }
            return new DelayAssessment(DelayReason.ON_TIME, "OK", "Restaurant is preparing your order.", elapsedSeconds, expiredOfferCount, lastPingAgeSec);
        }

        if (status == OrderStatus.READY) {
            if (order.getAssignedRiderId() == null) {
                if (dispatchJob != null && dispatchJob.getStatus() == DispatchJobStatus.EXHAUSTED) {
                    return new DelayAssessment(
                            DelayReason.NO_RIDER_AVAILABLE, "CRITICAL",
                            "No available rider could be found after maximum dispatch attempts.",
                            elapsedSeconds, expiredOfferCount, lastPingAgeSec
                    );
                }
                if (expiredOfferCount >= 1) {
                    return new DelayAssessment(
                            DelayReason.OFFER_TIMEOUT_RETRY,
                            expiredOfferCount >= 3 ? "CRITICAL" : "WARN",
                            expiredOfferCount + " rider offer(s) timed out; dispatch is searching for the next nearest rider.",
                            elapsedSeconds, expiredOfferCount, lastPingAgeSec
                    );
                }
                long readyWaitSec = order.getReadyAt() != null ? Duration.between(order.getReadyAt(), now).toSeconds() : 0;
                if (readyWaitSec >= 120) {
                    return new DelayAssessment(
                            DelayReason.NO_RIDER_AVAILABLE, "WARN",
                            "Order has been ready for " + (readyWaitSec / 60) + " min waiting for a free rider nearby.",
                            elapsedSeconds, expiredOfferCount, lastPingAgeSec
                    );
                }
                return new DelayAssessment(DelayReason.ON_TIME, "OK", "Order is ready and being offered to a nearby rider.", elapsedSeconds, expiredOfferCount, lastPingAgeSec);
            }
            // Assigned rider heading to restaurant
            if (lastPingAgeSec != null && lastPingAgeSec > 45) {
                return new DelayAssessment(
                        DelayReason.RIDER_GPS_STALE,
                        lastPingAgeSec >= 60 ? "CRITICAL" : "WARN",
                        "Assigned rider GPS has not updated for " + lastPingAgeSec + " seconds.",
                        elapsedSeconds, expiredOfferCount, lastPingAgeSec
                );
            }
            return new DelayAssessment(DelayReason.ON_TIME, "OK", "Rider is assigned and heading to pick up the order.", elapsedSeconds, expiredOfferCount, lastPingAgeSec);
        }

        // PICKED_UP
        if (lastPingAgeSec != null && lastPingAgeSec > 45) {
            return new DelayAssessment(
                    DelayReason.RIDER_GPS_STALE,
                    lastPingAgeSec >= 60 ? "CRITICAL" : "WARN",
                    "Rider GPS signal has been silent for " + lastPingAgeSec + " seconds during delivery.",
                    elapsedSeconds, expiredOfferCount, lastPingAgeSec
            );
        }
        if (riderLocation != null && riderLocation.speedMps() != null && riderLocation.speedMps() < 2.78 && riderLocation.speedMps() >= 0) {
            return new DelayAssessment(
                    DelayReason.SLOW_TRANSIT, "WARN",
                    "Rider is moving slowly (~" + Math.round(riderLocation.speedMps() * 3.6) + " km/h), possibly due to traffic.",
                    elapsedSeconds, expiredOfferCount, lastPingAgeSec
            );
        }
        if (order.getPickedUpAt() != null && eta != null) {
            long transitSec = Duration.between(order.getPickedUpAt(), now).toSeconds();
            if (transitSec > Math.max(1800L, eta.etaSeconds() + 900L)) {
                return new DelayAssessment(
                        DelayReason.SLOW_TRANSIT, "WARN",
                        "Delivery transit has exceeded expected duration (" + (transitSec / 60) + " min elapsed).",
                        elapsedSeconds, expiredOfferCount, lastPingAgeSec
                );
            }
        }
        return new DelayAssessment(DelayReason.ON_TIME, "OK", "Rider is on the way with your order.", elapsedSeconds, expiredOfferCount, lastPingAgeSec);
    }
}
