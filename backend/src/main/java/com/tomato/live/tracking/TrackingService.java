package com.tomato.live.tracking;

import com.tomato.live.auth.Role;
import com.tomato.live.common.error.ApiException;
import com.tomato.live.common.error.ErrorCode;
import com.tomato.live.common.security.JwtPrincipal;
import com.tomato.live.location.LocationStore;
import com.tomato.live.order.Order;
import com.tomato.live.order.OrderRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.time.Clock;
import java.time.Instant;

@Service
public class TrackingService {

    private final OrderRepository orderRepository;
    private final LocationStore locationStore;
    private final EtaCalculator etaCalculator;
    private final SseRegistry sseRegistry;
    private final Clock clock;

    public TrackingService(
            OrderRepository orderRepository,
            LocationStore locationStore,
            EtaCalculator etaCalculator,
            SseRegistry sseRegistry,
            Clock clock
    ) {
        this.orderRepository = orderRepository;
        this.locationStore = locationStore;
        this.etaCalculator = etaCalculator;
        this.sseRegistry = sseRegistry;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public SseEmitter subscribeOrder(String orderId, JwtPrincipal principal) {
        Order order = orderRepository.findById(orderId)
                .orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND, "Order not found: " + orderId));
        authorize(order, principal);

        SseEmitter emitter = sseRegistry.registerOrder(orderId);
        TrackingEvent snapshot = buildSnapshot(order);
        sseRegistry.trySend(emitter, "snapshot", snapshot);

        if (order.getStatus().isTerminal()) {
            sseRegistry.completeOrder(orderId);
        }
        return emitter;
    }

    public SseEmitter subscribeOps() {
        SseEmitter emitter = sseRegistry.registerOps();
        TrackingEvent hello = new TrackingEvent(
                "ops.connected", null, null, null, null, null, null, null,
                null, null, null, null, null, Instant.now(clock)
        );
        sseRegistry.trySend(emitter, "ops.connected", hello);
        return emitter;
    }

    public TrackingEvent buildSnapshot(Order order) {
        Instant now = Instant.now(clock);
        LocationStore.RiderLocation loc = order.getAssignedRiderId() != null
                ? locationStore.getRiderLocation(order.getAssignedRiderId()).orElse(null)
                : null;
        EtaCalculator.EtaEstimate eta = etaCalculator.estimate(order, loc, now);
        return new TrackingEvent(
                "snapshot",
                order.getId(),
                order.getStatus().name(),
                order.getAssignedRiderId(),
                loc != null ? loc.lat() : null,
                loc != null ? loc.lng() : null,
                loc != null ? loc.heading() : null,
                loc != null ? loc.speedMps() : null,
                eta.etaSeconds(),
                eta.etaMinutes(),
                eta.distanceRemainingKm(),
                null,
                null,
                now
        );
    }

    private void authorize(Order order, JwtPrincipal principal) {
        if (principal.role() == Role.ADMIN) {
            return;
        }
        boolean allowed = order.getCustomerId().equals(principal.actorId())
                || order.getRestaurantId().equals(principal.actorId())
                || (order.getAssignedRiderId() != null && order.getAssignedRiderId().equals(principal.actorId()));
        if (!allowed) {
            throw new ApiException(ErrorCode.FORBIDDEN, "You do not have permission to track this order");
        }
    }
}
