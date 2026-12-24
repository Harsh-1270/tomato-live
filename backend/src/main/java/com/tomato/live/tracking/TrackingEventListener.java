package com.tomato.live.tracking;

import com.tomato.live.dispatch.OfferCreatedEvent;
import com.tomato.live.dispatch.OrderAssignedEvent;
import com.tomato.live.location.LocationStore;
import com.tomato.live.location.RiderLocationUpdatedEvent;
import com.tomato.live.order.Order;
import com.tomato.live.order.OrderRepository;
import com.tomato.live.order.OrderStatusChangedEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.List;

/**
 * Bridges domain events from location/, order/, and dispatch/ into live SSE + Redis Pub/Sub streams.
 * Every listener isolates tracking errors so a closed browser tab or cache blip NEVER breaks
 * a committed payment webhook, order transition, or dispatch assignment.
 */
@Component
public class TrackingEventListener {

    private static final Logger log = LoggerFactory.getLogger(TrackingEventListener.class);

    private final OrderRepository orderRepository;
    private final LocationStore locationStore;
    private final EtaCalculator etaCalculator;
    private final TrackingPublisher publisher;

    public TrackingEventListener(
            OrderRepository orderRepository,
            LocationStore locationStore,
            EtaCalculator etaCalculator,
            TrackingPublisher publisher
    ) {
        this.orderRepository = orderRepository;
        this.locationStore = locationStore;
        this.etaCalculator = etaCalculator;
        this.publisher = publisher;
    }

    @EventListener
    public void onRiderLocation(RiderLocationUpdatedEvent evt) {
        try {
            publisher.publishOpsEvent(new TrackingEvent(
                    "rider.location", null, null, evt.riderId(),
                    evt.lat(), evt.lng(), evt.heading(), evt.speedMps(),
                    null, null, null, evt.activeOrderIds().size() > 1, null, evt.recordedAt()
            ));

            if (evt.activeOrderIds().isEmpty()) {
                return;
            }
            LocationStore.RiderLocation loc = new LocationStore.RiderLocation(
                    evt.riderId(), evt.lat(), evt.lng(), evt.heading(), evt.speedMps(), evt.recordedAt().toEpochMilli()
            );
            List<Order> activeOrders = orderRepository.findAllById(evt.activeOrderIds());
            for (Order order : activeOrders) {
                if (order.getStatus().isTerminal()) {
                    continue;
                }
                EtaCalculator.EtaEstimate eta = etaCalculator.estimate(order, loc, evt.recordedAt());
                TrackingEvent te = new TrackingEvent(
                        "rider.location",
                        order.getId(),
                        order.getStatus().name(),
                        evt.riderId(),
                        evt.lat(),
                        evt.lng(),
                        evt.heading(),
                        evt.speedMps(),
                        eta.etaSeconds(),
                        eta.etaMinutes(),
                        eta.distanceRemainingKm(),
                        activeOrders.size() > 1,
                        null,
                        evt.recordedAt()
                );
                publisher.publishOrderEvent(te);
            }
        } catch (Exception ex) {
            log.warn("Tracking publish failed on rider location {}: {}", evt.riderId(), ex.getMessage());
        }
    }

    @EventListener
    public void onOrderAssigned(OrderAssignedEvent evt) {
        try {
            Order order = orderRepository.findById(evt.orderId()).orElse(null);
            LocationStore.RiderLocation loc = locationStore.getRiderLocation(evt.riderId()).orElse(null);
            EtaCalculator.EtaEstimate eta = order != null ? etaCalculator.estimate(order, loc, evt.assignedAt()) : null;

            TrackingEvent te = new TrackingEvent(
                    "order.assigned",
                    evt.orderId(),
                    order != null ? order.getStatus().name() : "READY",
                    evt.riderId(),
                    loc != null ? loc.lat() : null,
                    loc != null ? loc.lng() : null,
                    loc != null ? loc.heading() : null,
                    loc != null ? loc.speedMps() : null,
                    eta != null ? eta.etaSeconds() : null,
                    eta != null ? eta.etaMinutes() : null,
                    eta != null ? eta.distanceRemainingKm() : null,
                    evt.batched(),
                    evt.batchWithOrderId(),
                    evt.assignedAt()
            );
            publisher.publishOrderEvent(te);
            publisher.publishOpsEvent(te);
        } catch (Exception ex) {
            log.warn("Tracking publish failed on order assigned {}: {}", evt.orderId(), ex.getMessage());
        }
    }

    @EventListener
    public void onOrderStatusChanged(OrderStatusChangedEvent evt) {
        try {
            Order order = orderRepository.findById(evt.orderId()).orElse(null);
            LocationStore.RiderLocation loc = evt.assignedRiderId() != null
                    ? locationStore.getRiderLocation(evt.assignedRiderId()).orElse(null)
                    : null;
            EtaCalculator.EtaEstimate eta = order != null ? etaCalculator.estimate(order, loc, evt.changedAt()) : null;

            TrackingEvent te = new TrackingEvent(
                    "order.status",
                    evt.orderId(),
                    evt.toStatus().name(),
                    evt.assignedRiderId(),
                    loc != null ? loc.lat() : null,
                    loc != null ? loc.lng() : null,
                    loc != null ? loc.heading() : null,
                    loc != null ? loc.speedMps() : null,
                    eta != null ? eta.etaSeconds() : null,
                    eta != null ? eta.etaMinutes() : null,
                    eta != null ? eta.distanceRemainingKm() : null,
                    null,
                    null,
                    evt.changedAt()
            );
            publisher.publishOrderEvent(te);
            publisher.publishOpsEvent(te);
        } catch (Exception ex) {
            log.warn("Tracking publish failed on order status {}: {}", evt.orderId(), ex.getMessage());
        }
    }

    @EventListener
    public void onOfferCreated(OfferCreatedEvent evt) {
        try {
            publisher.publishOpsEvent(new TrackingEvent(
                    "offer.created",
                    evt.orderId(),
                    "READY",
                    evt.riderId(),
                    null, null, null, null, null, null, null,
                    evt.batched(), null, Instant.now()
            ));
        } catch (Exception ex) {
            log.warn("Tracking publish failed on offer created {}: {}", evt.offerId(), ex.getMessage());
        }
    }
}
