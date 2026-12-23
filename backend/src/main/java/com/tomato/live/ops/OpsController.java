package com.tomato.live.ops;

import com.tomato.live.auth.Actor;
import com.tomato.live.auth.ActorRepository;
import com.tomato.live.auth.Rider;
import com.tomato.live.auth.RiderRepository;
import com.tomato.live.auth.Role;
import com.tomato.live.common.AppProperties;
import com.tomato.live.dispatch.DispatchOffer;
import com.tomato.live.dispatch.DispatchOfferRepository;
import com.tomato.live.dispatch.DispatchOfferStatus;
import com.tomato.live.dispatch.SurgeService;
import com.tomato.live.location.LocationStore;
import com.tomato.live.order.*;
import com.tomato.live.support.DelayClassifier;
import com.tomato.live.support.DelayReason;
import com.tomato.live.tracking.EtaCalculator;
import com.tomato.live.tracking.TrackingService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.stream.Collectors;

/**
 * Operations Command Center read APIs (frozen contract for Day 4 React SaaS UI).
 * All endpoints strictly require ROLE_ADMIN.
 */
@RestController
@RequestMapping("/api/ops")
@PreAuthorize("hasRole('ADMIN')")
@Tag(name = "Ops", description = "Operations dashboard APIs, delay classifier feed, and multiplexed SSE stream")
public class OpsController {

    public record Coords(double lat, double lng) {}

    public record OverviewResponse(
            int totalActiveOrders,
            Map<String, Long> ordersByStatus,
            int totalRiders,
            int onlineRiders,
            int busyRiders,
            int delayedOrders,
            int exhaustedJobs,
            double maxSurgeMultiplier,
            Long avgDispatchLatencyMs,
            Instant generatedAt
    ) {}

    public record OpsRiderDto(
            String id,
            String name,
            boolean online,
            Double lat,
            Double lng,
            Double heading,
            Double speedKmh,
            Long lastSeenSecondsAgo,
            int activeOrders,
            int maxCapacity
    ) {}

    public record OpsOrderDto(
            String id,
            OrderStatus status,
            PaymentStatus paymentStatus,
            BigDecimal total,
            String customerId,
            String restaurantId,
            String assignedRiderId,
            Coords pickup,
            Coords drop,
            int etaSeconds,
            int etaMinutes,
            String delayReason,
            String delaySeverity,
            boolean batched,
            String batchWithOrderId,
            Double detourKm,
            Instant createdAt,
            Instant readyAt,
            Instant assignedAt
    ) {}

    public record DelayAlertDto(
            String orderId,
            OrderStatus status,
            String assignedRiderId,
            DelayReason delayReason,
            String severity,
            String summary,
            long elapsedSeconds,
            long expiredOfferCount,
            Long riderLastPingSecondsAgo,
            int etaMinutes
    ) {}

    public record RestaurantPinDto(String id, String name, Double lat, Double lng) {}

    private final OrderRepository orderRepository;
    private final RiderRepository riderRepository;
    private final ActorRepository actorRepository;
    private final DispatchJobRepository dispatchJobRepository;
    private final DispatchOfferRepository offerRepository;
    private final LocationStore locationStore;
    private final EtaCalculator etaCalculator;
    private final DelayClassifier delayClassifier;
    private final SurgeService surgeService;
    private final TrackingService trackingService;
    private final AppProperties properties;
    private final Clock clock;

    public OpsController(
            OrderRepository orderRepository,
            RiderRepository riderRepository,
            ActorRepository actorRepository,
            DispatchJobRepository dispatchJobRepository,
            DispatchOfferRepository offerRepository,
            LocationStore locationStore,
            EtaCalculator etaCalculator,
            DelayClassifier delayClassifier,
            SurgeService surgeService,
            TrackingService trackingService,
            AppProperties properties,
            Clock clock
    ) {
        this.orderRepository = orderRepository;
        this.riderRepository = riderRepository;
        this.actorRepository = actorRepository;
        this.dispatchJobRepository = dispatchJobRepository;
        this.offerRepository = offerRepository;
        this.locationStore = locationStore;
        this.etaCalculator = etaCalculator;
        this.delayClassifier = delayClassifier;
        this.surgeService = surgeService;
        this.trackingService = trackingService;
        this.properties = properties;
        this.clock = clock;
    }

    @GetMapping("/overview")
    @Operation(summary = "KPI summary for the Ops Command Center")
    public ResponseEntity<OverviewResponse> overview() {
        Instant now = Instant.now(clock);
        long minLastSeenMs = now.toEpochMilli() - (properties.location().offlineThresholdSeconds() * 1000L);

        List<Order> recent = orderRepository.findTop100ByOrderByCreatedAtDesc();
        Map<String, Long> byStatus = new LinkedHashMap<>();
        for (OrderStatus s : OrderStatus.values()) {
            byStatus.put(s.name(), 0L);
        }
        int activeCount = 0;
        int delayedCount = 0;
        long latencySum = 0;
        int latencyCount = 0;

        for (Order o : recent) {
            byStatus.merge(o.getStatus().name(), 1L, Long::sum);
            if (!o.getStatus().isTerminal()) {
                activeCount++;
                LocationStore.RiderLocation loc = o.getAssignedRiderId() != null
                        ? locationStore.getRiderLocation(o.getAssignedRiderId()).orElse(null) : null;
                DispatchJob job = dispatchJobRepository.findByOrderId(o.getId()).orElse(null);
                long exp = offerRepository.countByOrderIdAndStatus(o.getId(), DispatchOfferStatus.EXPIRED);
                DelayClassifier.DelayAssessment a = delayClassifier.classify(o, job, exp, loc, etaCalculator.estimate(o, loc, now), now);
                if (a.reason() != DelayReason.ON_TIME) {
                    delayedCount++;
                }
            }
            if (o.getReadyAt() != null && o.getAssignedAt() != null) {
                latencySum += Math.max(0, Duration.between(o.getReadyAt(), o.getAssignedAt()).toMillis());
                latencyCount++;
            }
        }

        List<Rider> riders = riderRepository.findAll();
        Set<String> onlineIds = locationStore.getAllOnlineLocations(minLastSeenMs).stream()
                .map(LocationStore.RiderLocation::riderId)
                .collect(Collectors.toSet());
        int busy = (int) riders.stream().filter(r -> r.getActiveOrders() > 0).count();
        int exhausted = (int) dispatchJobRepository.findAll().stream()
                .filter(j -> j.getStatus() == DispatchJobStatus.EXHAUSTED).count();
        double maxSurge = surgeService.computeSnapshot().cells().values().stream()
                .mapToDouble(SurgeService.SurgeCell::surgeMultiplier)
                .max().orElse(1.0);

        return ResponseEntity.ok(new OverviewResponse(
                activeCount,
                byStatus,
                riders.size(),
                onlineIds.size(),
                busy,
                delayedCount,
                exhausted,
                maxSurge,
                latencyCount == 0 ? null : latencySum / latencyCount,
                now
        ));
    }

    @GetMapping("/riders")
    @Operation(summary = "List riders with live Redis GEO coordinates, online state, and load")
    public ResponseEntity<List<OpsRiderDto>> riders() {
        Instant now = Instant.now(clock);
        long offlineMs = properties.location().offlineThresholdSeconds() * 1000L;
        Map<String, String> names = actorRepository.findByRole(Role.RIDER).stream()
                .collect(Collectors.toMap(Actor::getId, Actor::getName));

        List<OpsRiderDto> out = riderRepository.findAll().stream().map(r -> {
            LocationStore.RiderLocation loc = locationStore.getRiderLocation(r.getId()).orElse(null);
            Long ageSec = loc != null ? Math.max(0, (now.toEpochMilli() - loc.lastSeenMs()) / 1000L) : null;
            boolean online = loc != null && (now.toEpochMilli() - loc.lastSeenMs()) <= offlineMs;
            Double lat = loc != null ? Double.valueOf(loc.lat()) : r.getLastLat();
            Double lng = loc != null ? Double.valueOf(loc.lng()) : r.getLastLng();
            Double heading = loc != null ? loc.heading() : null;
            Double speedKmh = (loc != null && loc.speedMps() != null)
                    ? Double.valueOf(Math.round(loc.speedMps() * 3.6 * 10.0) / 10.0)
                    : null;
            return new OpsRiderDto(
                    r.getId(), names.getOrDefault(r.getId(), r.getId()),
                    online, lat, lng, heading, speedKmh, ageSec,
                    r.getActiveOrders(), r.getMaxCapacity()
            );
        }).toList();
        return ResponseEntity.ok(out);
    }

    @GetMapping("/restaurants")
    @Operation(summary = "List restaurant locations for the Ops city map")
    public ResponseEntity<List<RestaurantPinDto>> restaurants() {
        List<RestaurantPinDto> pins = actorRepository.findByRole(Role.RESTAURANT).stream()
                .map(a -> new RestaurantPinDto(a.getId(), a.getName(), a.getLat(), a.getLng()))
                .toList();
        return ResponseEntity.ok(pins);
    }

    @GetMapping("/orders")
    @Operation(summary = "List recent orders with live ETA, delay reason, and batching info")
    public ResponseEntity<List<OpsOrderDto>> orders() {
        Instant now = Instant.now(clock);
        List<Order> recent = orderRepository.findTop100ByOrderByCreatedAtDesc();

        List<OpsOrderDto> out = recent.stream().map(o -> {
            LocationStore.RiderLocation loc = o.getAssignedRiderId() != null
                    ? locationStore.getRiderLocation(o.getAssignedRiderId()).orElse(null) : null;
            EtaCalculator.EtaEstimate eta = etaCalculator.estimate(o, loc, now);
            DispatchJob job = dispatchJobRepository.findByOrderId(o.getId()).orElse(null);
            long exp = offerRepository.countByOrderIdAndStatus(o.getId(), DispatchOfferStatus.EXPIRED);
            DelayClassifier.DelayAssessment delay = delayClassifier.classify(o, job, exp, loc, eta, now);

            Optional<DispatchOffer> accepted = offerRepository.findByOrderIdOrderByCreatedAtDesc(o.getId()).stream()
                    .filter(off -> off.getStatus() == DispatchOfferStatus.ACCEPTED)
                    .findFirst();

            return new OpsOrderDto(
                    o.getId(), o.getStatus(), o.getPaymentStatus(), o.getTotal(),
                    o.getCustomerId(), o.getRestaurantId(), o.getAssignedRiderId(),
                    new Coords(o.getPickupLat(), o.getPickupLng()),
                    new Coords(o.getDropLat(), o.getDropLng()),
                    eta.etaSeconds(), eta.etaMinutes(),
                    delay.reason().name(), delay.severity(),
                    accepted.map(DispatchOffer::isBatched).orElse(false),
                    accepted.map(DispatchOffer::getBatchWithOrderId).orElse(null),
                    accepted.map(DispatchOffer::getDetourKm).orElse(null),
                    o.getCreatedAt(), o.getReadyAt(), o.getAssignedAt()
            );
        }).toList();
        return ResponseEntity.ok(out);
    }

    @GetMapping("/delays")
    @Operation(summary = "Classified active order delays sorted by severity for ops intervention")
    public ResponseEntity<List<DelayAlertDto>> delays() {
        Instant now = Instant.now(clock);
        List<Order> active = orderRepository.findByStatusIn(List.of(
                OrderStatus.PLACED, OrderStatus.ACCEPTED, OrderStatus.READY, OrderStatus.PICKED_UP
        ));

        List<DelayAlertDto> alerts = new ArrayList<>();
        for (Order o : active) {
            LocationStore.RiderLocation loc = o.getAssignedRiderId() != null
                    ? locationStore.getRiderLocation(o.getAssignedRiderId()).orElse(null) : null;
            EtaCalculator.EtaEstimate eta = etaCalculator.estimate(o, loc, now);
            DispatchJob job = dispatchJobRepository.findByOrderId(o.getId()).orElse(null);
            long exp = offerRepository.countByOrderIdAndStatus(o.getId(), DispatchOfferStatus.EXPIRED);
            DelayClassifier.DelayAssessment a = delayClassifier.classify(o, job, exp, loc, eta, now);
            if (a.reason() != DelayReason.ON_TIME) {
                alerts.add(new DelayAlertDto(
                        o.getId(), o.getStatus(), o.getAssignedRiderId(),
                        a.reason(), a.severity(), a.summary(),
                        a.elapsedSeconds(), a.expiredOfferCount(), a.riderLastPingSecondsAgo(),
                        eta.etaMinutes()
                ));
            }
        }
        alerts.sort(Comparator.comparingInt((DelayAlertDto d) -> "CRITICAL".equals(d.severity()) ? 0 : 1)
                .thenComparingLong(d -> -d.elapsedSeconds()));
        return ResponseEntity.ok(alerts);
    }

    @GetMapping(value = "/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    @Operation(summary = "Single multiplexed SSE stream for the live Ops Command Center map")
    public SseEmitter streamOps(HttpServletResponse response) {
        response.setHeader("X-Accel-Buffering", "no");
        response.setHeader("Cache-Control", "no-cache");
        return trackingService.subscribeOps();
    }
}
