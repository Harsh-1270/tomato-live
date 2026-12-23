package com.tomato.live.tracking;

import com.tomato.live.dispatch.OfferCreatedEvent;
import com.tomato.live.dispatch.OrderAssignedEvent;
import com.tomato.live.location.LocationStore;
import com.tomato.live.location.RiderLocationUpdatedEvent;
import com.tomato.live.order.Order;
import com.tomato.live.order.OrderRepository;
import com.tomato.live.order.OrderStatusChangedEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.List;

/**
 * Bridges domain events from location/, order/, and dispatch/ into live SSE + Redis Pub/Sub streams.
 * Automatically fans out every GPS ping to ALL active orders carried by a batched rider.
 */
@Component
public class TrackingEventListener {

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
        // Always forward live rider dot to the multiplexed Ops map stream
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
    }

    @EventListener
    public void onOrderAssigned(OrderAssignedEvent evt) {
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
    }

    @EventListener
    public void onOrderStatusChanged(OrderStatusChangedEvent evt) {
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
    }

    @EventListener
    public void onOfferCreated(OfferCreatedEvent evt) {
        publisher.publishOpsEvent(new TrackingEvent(
                "offer.created",
                evt.orderId(),
                "READY",
                evt.riderId(),
                null, null, null, null, null, null, null,
                evt.batched(), null, Instant.now()
        ));
    }
}
