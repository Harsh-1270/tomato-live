package com.tomato.live.support;

import com.tomato.live.auth.Role;
import com.tomato.live.common.error.ApiException;
import com.tomato.live.common.error.ErrorCode;
import com.tomato.live.common.security.JwtPrincipal;
import com.tomato.live.dispatch.DispatchOfferRepository;
import com.tomato.live.dispatch.DispatchOfferStatus;
import com.tomato.live.location.LocationStore;
import com.tomato.live.order.*;
import com.tomato.live.tracking.EtaCalculator;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Strict, read-only, IDOR-safe tools exposed to the AI support agent (M7).
 * Every single tool validates that the caller owns the order (or is ADMIN)
 * and reads exclusively from real MySQL + Redis state.
 */
@Component
public class SupportTools {

    private final OrderRepository orderRepository;
    private final OrderEventRepository orderEventRepository;
    private final DispatchJobRepository dispatchJobRepository;
    private final DispatchOfferRepository offerRepository;
    private final LocationStore locationStore;
    private final EtaCalculator etaCalculator;
    private final DelayClassifier delayClassifier;
    private final Clock clock;

    public SupportTools(
            OrderRepository orderRepository,
            OrderEventRepository orderEventRepository,
            DispatchJobRepository dispatchJobRepository,
            DispatchOfferRepository offerRepository,
            LocationStore locationStore,
            EtaCalculator etaCalculator,
            DelayClassifier delayClassifier,
            Clock clock
    ) {
        this.orderRepository = orderRepository;
        this.orderEventRepository = orderEventRepository;
        this.dispatchJobRepository = dispatchJobRepository;
        this.offerRepository = offerRepository;
        this.locationStore = locationStore;
        this.etaCalculator = etaCalculator;
        this.delayClassifier = delayClassifier;
        this.clock = clock;
    }

    public Map<String, Object> executeTool(String name, String orderId, JwtPrincipal caller) {
        return switch (name) {
            case "get_order_status" -> getOrderStatus(orderId, caller);
            case "get_order_timeline" -> getOrderTimeline(orderId, caller);
            case "get_delivery_eta" -> getDeliveryEta(orderId, caller);
            case "get_rider_tracking_health" -> getRiderTrackingHealth(orderId, caller);
            default -> Map.of("error", "Unknown tool: " + name);
        };
    }

    public Map<String, Object> getOrderStatus(String orderId, JwtPrincipal caller) {
        Order order = loadAuthorized(orderId, caller);
        if (order == null) {
            return Map.of("found", false, "order_id", orderId);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("found", true);
        out.put("order_id", order.getId());
        out.put("status", order.getStatus().name());
        out.put("payment_status", order.getPaymentStatus().name());
        out.put("total", order.getTotal().toPlainString());
        out.put("assigned_rider_id", order.getAssignedRiderId());
        out.put("placed_at", order.getPlacedAt().toString());
        out.put("ready_at", order.getReadyAt() != null ? order.getReadyAt().toString() : null);
        out.put("picked_up_at", order.getPickedUpAt() != null ? order.getPickedUpAt().toString() : null);
        out.put("delivered_at", order.getDeliveredAt() != null ? order.getDeliveredAt().toString() : null);
        return out;
    }

    public Map<String, Object> getOrderTimeline(String orderId, JwtPrincipal caller) {
        Order order = loadAuthorized(orderId, caller);
        if (order == null) {
            return Map.of("found", false, "order_id", orderId);
        }
        List<Map<String, Object>> events = orderEventRepository.findByOrderIdOrderByCreatedAtAsc(orderId).stream()
                .map(e -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("event_type", e.getEventType());
                    m.put("to_status", e.getToStatus().name());
                    m.put("at", e.getCreatedAt().toString());
                    return m;
                })
                .toList();
        return Map.of("found", true, "order_id", orderId, "events", events);
    }

    public Map<String, Object> getDeliveryEta(String orderId, JwtPrincipal caller) {
        Order order = loadAuthorized(orderId, caller);
        if (order == null) {
            return Map.of("found", false, "order_id", orderId);
        }
        Instant now = Instant.now(clock);
        LocationStore.RiderLocation loc = order.getAssignedRiderId() != null
                ? locationStore.getRiderLocation(order.getAssignedRiderId()).orElse(null)
                : null;
        EtaCalculator.EtaEstimate eta = etaCalculator.estimate(order, loc, now);
        DispatchJob job = dispatchJobRepository.findByOrderId(orderId).orElse(null);
        long expiredOffers = offerRepository.countByOrderIdAndStatus(orderId, DispatchOfferStatus.EXPIRED);
        DelayClassifier.DelayAssessment assessment = delayClassifier.classify(order, job, expiredOffers, loc, eta, now);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("found", true);
        out.put("order_id", orderId);
        out.put("eta_seconds", eta.etaSeconds());
        out.put("eta_minutes", eta.etaMinutes());
        out.put("distance_remaining_km", eta.distanceRemainingKm());
        out.put("delay_reason", assessment.reason().name());
        out.put("delay_summary", assessment.summary());
        out.put("severity", assessment.severity());
        out.put("expired_offer_count", assessment.expiredOfferCount());
        return out;
    }

    public Map<String, Object> getRiderTrackingHealth(String orderId, JwtPrincipal caller) {
        Order order = loadAuthorized(orderId, caller);
        if (order == null) {
            return Map.of("found", false, "order_id", orderId);
        }
        if (order.getAssignedRiderId() == null) {
            return Map.of("found", true, "rider_assigned", false);
        }
        LocationStore.RiderLocation loc = locationStore.getRiderLocation(order.getAssignedRiderId()).orElse(null);
        if (loc == null) {
            return Map.of("found", true, "rider_assigned", true, "rider_id", order.getAssignedRiderId(), "gps_available", false);
        }
        long ageSec = Math.max(0, (clock.millis() - loc.lastSeenMs()) / 1000L);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("found", true);
        out.put("rider_assigned", true);
        out.put("rider_id", loc.riderId());
        out.put("gps_available", true);
        out.put("lat", loc.lat());
        out.put("lng", loc.lng());
        out.put("online", ageSec <= 60);
        out.put("last_ping_seconds_ago", ageSec);
        out.put("speed_kmh", loc.speedMps() != null ? Math.round(loc.speedMps() * 3.6) : null);
        return out;
    }

    public Order loadAuthorized(String orderId, JwtPrincipal caller) {
        if (orderId == null || orderId.isBlank()) {
            return null;
        }
        Order order = orderRepository.findById(orderId).orElse(null);
        if (order == null) {
            return null;
        }
        if (caller.role() != Role.ADMIN
                && !order.getCustomerId().equals(caller.actorId())
                && !order.getRestaurantId().equals(caller.actorId())
                && (order.getAssignedRiderId() == null || !order.getAssignedRiderId().equals(caller.actorId()))) {
            throw new ApiException(ErrorCode.FORBIDDEN, "You do not have permission to access order " + orderId);
        }
        return order;
    }

    public static List<String> allToolNames() {
        return List.of("get_order_status", "get_order_timeline", "get_delivery_eta", "get_rider_tracking_health");
    }
}
