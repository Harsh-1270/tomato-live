package com.tomato.live.dispatch;

import com.tomato.live.auth.Rider;
import com.tomato.live.auth.RiderRepository;
import com.tomato.live.auth.Role;
import com.tomato.live.common.AppProperties;
import com.tomato.live.common.DbClock;
import com.tomato.live.common.Geohash;
import com.tomato.live.common.IdGenerator;
import com.tomato.live.common.error.ApiException;
import com.tomato.live.common.error.ErrorCode;
import com.tomato.live.common.security.JwtPrincipal;
import com.tomato.live.location.LocationStore;
import com.tomato.live.order.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.stream.Collectors;

@Service
public class DispatchService {

    private static final Logger log = LoggerFactory.getLogger(DispatchService.class);
    private static final double[] RADIUS_TIERS_KM = {3.0, 6.0, 10.0, 20.0};
    private static final long NO_RIDER_RETRY_SECONDS = 3L;

    public sealed interface AcceptOutcome permits AcceptOutcome.Accepted, AcceptOutcome.Rejected {
        record Accepted(DispatchDtos.AcceptOfferResponse response) implements AcceptOutcome {}
        record Rejected(ErrorCode code, String message) implements AcceptOutcome {}
    }

    private record ScoredCandidate(
            String riderId,
            double distanceKm,
            double score,
            boolean batched,
            String batchWithOrderId,
            Double detourKm
    ) {}

    private final OrderRepository orderRepository;
    private final RiderRepository riderRepository;
    private final DispatchJobRepository dispatchJobRepository;
    private final DispatchOfferRepository offerRepository;
    private final OrderEventRepository orderEventRepository;
    private final LocationStore locationStore;
    private final RouteBatcher routeBatcher;
    private final SurgeService surgeService;
    private final DbClock dbClock;
    private final Clock clock;
    private final AppProperties properties;
    private final ApplicationEventPublisher eventPublisher;
    private final TransactionTemplate requiresNewTx;

    public DispatchService(
            OrderRepository orderRepository,
            RiderRepository riderRepository,
            DispatchJobRepository dispatchJobRepository,
            DispatchOfferRepository offerRepository,
            OrderEventRepository orderEventRepository,
            LocationStore locationStore,
            RouteBatcher routeBatcher,
            SurgeService surgeService,
            DbClock dbClock,
            Clock clock,
            AppProperties properties,
            ApplicationEventPublisher eventPublisher,
            PlatformTransactionManager txManager
    ) {
        this.orderRepository = orderRepository;
        this.riderRepository = riderRepository;
        this.dispatchJobRepository = dispatchJobRepository;
        this.offerRepository = offerRepository;
        this.orderEventRepository = orderEventRepository;
        this.locationStore = locationStore;
        this.routeBatcher = routeBatcher;
        this.surgeService = surgeService;
        this.dbClock = dbClock;
        this.clock = clock;
        this.properties = properties;
        this.eventPublisher = eventPublisher;
        this.requiresNewTx = new TransactionTemplate(txManager);
        this.requiresNewTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    /**
     * Processes one dispatch job asynchronously (never called inside the order HTTP request).
     * Strict global lock order: orders -> riders -> dispatch_offers.
     */
    public boolean processJobByOrderId(String orderId) {
        Optional<DispatchJob> jobOpt = dispatchJobRepository.findByOrderId(orderId);
        return jobOpt.filter(job -> processJob(job.getId())).isPresent();
    }

    public boolean processJob(String jobId) {
        // Retry across distinct candidates without ever holding two rider locks in the same transaction
        // (guarantees strict 1 Order -> 1 Rider -> 1 Offer lock DAG, zero deadlocks under heavy bursts).
        Set<String> skippedThisTick = new HashSet<>();
        for (int tries = 0; tries < 5; tries++) {
            StepResult result = requiresNewTx.execute(tx -> processJobStep(jobId, skippedThisTick));
            if (result == null || result.done()) {
                return result != null && result.offered();
            }
            if (result.retrySkippingRiderId() != null) {
                skippedThisTick.add(result.retrySkippingRiderId());
            } else {
                return false;
            }
        }
        return false;
    }

    private record StepResult(boolean done, boolean offered, String retrySkippingRiderId) {
        static StepResult offeredOk() { return new StepResult(true, true, null); }
        static StepResult stop() { return new StepResult(true, false, null); }
        static StepResult retryWithout(String riderId) { return new StepResult(false, false, riderId); }
    }

    private StepResult processJobStep(String jobId, Set<String> skippedThisTick) {
        DispatchJob job = dispatchJobRepository.findById(jobId).orElse(null);
        if (job == null) {
            return StepResult.stop();
        }
        if (job.getStatus() == DispatchJobStatus.DONE
                || job.getStatus() == DispatchJobStatus.CANCELLED
                || job.getStatus() == DispatchJobStatus.EXHAUSTED) {
            return StepResult.stop();
        }

        // LOCK 1: orders row first (global DAG lock order)
        Order order = orderRepository.findByIdForUpdate(job.getOrderId()).orElse(null);
        Instant dbNow = dbClock.now();
        if (order == null || order.getStatus() == OrderStatus.CANCELLED) {
            expirePendingOffersForOrder(job.getOrderId(), DispatchOfferStatus.CANCELLED, dbNow);
            job.setStatus(DispatchJobStatus.CANCELLED, dbNow);
            dispatchJobRepository.save(job);
            return StepResult.stop();
        }
        if (order.getStatus() != OrderStatus.READY || order.getAssignedRiderId() != null) {
            expirePendingOffersForOrder(order.getId(), DispatchOfferStatus.SUPERSEDED, dbNow);
            job.setStatus(DispatchJobStatus.DONE, dbNow);
            dispatchJobRepository.save(job);
            return StepResult.stop();
        }

        // Check if an active offer already exists; expire it if past DB clock NOW(6)
        List<DispatchOffer> pendingOffers = offerRepository.findPendingByOrderIdForUpdate(order.getId());
        for (DispatchOffer existing : pendingOffers) {
            if (dbNow.isBefore(existing.getExpiresAt())) {
                // Still live — reschedule wake-up at exact expiry time WITHOUT burning an attempt
                job.rescheduleWaitingOffer(existing.getExpiresAt(), dbNow);
                dispatchJobRepository.save(job);
                return StepResult.stop();
            }
            existing.expire(dbNow);
            // CRITICAL (MySQL 8): flush EXPIRED before inserting next PENDING so generated pending_order_key frees up!
            offerRepository.saveAndFlush(existing);
            orderEventRepository.save(new OrderEvent(
                    IdGenerator.next("evt"), order.getId(), OrderStatus.READY, OrderStatus.READY,
                    "dispatch_worker", "SYSTEM", "OFFER_EXPIRED",
                    "{\"offer_id\":\"" + existing.getId() + "\",\"rider_id\":\"" + existing.getRiderId() + "\"}",
                    dbNow
            ));
        }

        // Compute surge context & priority (Bonus #2)
        SurgeService.SurgeSnapshot surge = surgeService.computeSnapshot();
        String orderCell = Geohash.encode(order.getPickupLat(), order.getPickupLng(), SurgeService.GEOHASH_PRECISION);
        SurgeService.SurgeCell cellInfo = surge.cells().get(orderCell);
        double surgeMult = cellInfo != null ? cellInfo.surgeMultiplier() : 1.0;
        long waitSeconds = order.getReadyAt() != null ? Duration.between(order.getReadyAt(), dbNow).toSeconds() : 0;
        int priority = SurgeService.priorityFor(surgeMult, waitSeconds);

        // Determine search radius tier (3 -> 6 -> 10 -> 20 km)
        double radiusKm = radiusForAttempt(job.getAttempt(), properties.dispatch().initialRadiusKm());

        // Riders who already received an offer for this order (or contended this tick) are skipped
        Set<String> alreadyOffered = new HashSet<>(offerRepository.findOfferedRiderIdsByOrderId(order.getId()));
        alreadyOffered.addAll(skippedThisTick);
        // Use the SAME UTC Clock that LocationService stamped lastSeenMs with (immune to DB OS timezone skew!)
        long minLastSeenMs = clock.millis() - (properties.location().offlineThresholdSeconds() * 1000L);

        List<LocationStore.NearbyRider> nearby = locationStore.findNearbyOnline(
                order.getPickupLat(), order.getPickupLng(), radiusKm, 50, minLastSeenMs
        );

        List<LocationStore.NearbyRider> eligibleGeo = nearby.stream()
                .filter(nr -> !alreadyOffered.contains(nr.riderId()))
                .toList();

        List<ScoredCandidate> candidates = scoreCandidates(order, orderCell, eligibleGeo, surge, dbNow);

        if (!candidates.isEmpty()) {
            ScoredCandidate cand = candidates.get(0);
            // LOCK 2: strictly ONE rider row per transaction (global order: 1 order -> 1 rider -> 1 offer)
            Rider rider = riderRepository.findByIdForUpdate(cand.riderId()).orElse(null);
            if (rider == null) {
                return StepResult.retryWithout(cand.riderId());
            }
            // Anti-thundering-herd soft capacity reservation: active_orders + unexpired pending offers < max_capacity
            long activePending = offerRepository.countActivePendingForRider(rider.getId(), dbNow);
            if (rider.getActiveOrders() + activePending >= rider.getMaxCapacity()) {
                return StepResult.retryWithout(cand.riderId());
            }

            Instant expiresAt = dbNow.plusSeconds(properties.dispatch().offerTtlSeconds());
            String offerId = IdGenerator.next("off");
            DispatchOffer offer = new DispatchOffer(
                    offerId,
                    order.getId(),
                    rider.getId(),
                    job.getAttempt() + 1,
                    round2(cand.distanceKm()),
                    cand.batched(),
                    cand.batchWithOrderId(),
                    cand.detourKm(),
                    expiresAt,
                    dbNow
            );
            offerRepository.saveAndFlush(offer);

            job.scheduleWaitingOffer(expiresAt, priority, radiusKm, dbNow);
            dispatchJobRepository.save(job);

            orderEventRepository.save(new OrderEvent(
                    IdGenerator.next("evt"), order.getId(), OrderStatus.READY, OrderStatus.READY,
                    "dispatch_worker", "SYSTEM", "OFFER_CREATED",
                    "{\"offer_id\":\"" + offerId + "\",\"rider_id\":\"" + rider.getId()
                            + "\",\"distance_km\":" + round2(cand.distanceKm())
                            + ",\"batched\":" + cand.batched() + "}",
                    dbNow
            ));

            OfferCreatedEvent evt = new OfferCreatedEvent(offerId, order.getId(), rider.getId(), cand.batched(), expiresAt);
            afterCommit(() -> eventPublisher.publishEvent(evt));
            log.info("Created offer {} for order {} -> rider {} ({} km, batched={})",
                    offerId, order.getId(), rider.getId(), round2(cand.distanceKm()), cand.batched());
            return StepResult.offeredOk();
        }

        // No eligible rider right now: expand radius & retry with capped backoff (~8 min total window)
        double nextRadius = radiusForAttempt(job.getAttempt() + 1, properties.dispatch().initialRadiusKm());
        long backoffSec = job.getAttempt() < 10 ? NO_RIDER_RETRY_SECONDS : (job.getAttempt() < 25 ? 5L : 10L);
        if (job.getAttempt() + 1 >= job.getMaxAttempts()) {
            job.markExhausted("No available rider found within " + radiusKm + " km after " + (job.getAttempt() + 1) + " attempts", dbNow);
            log.warn("Dispatch exhausted for order {} after {} attempts", order.getId(), job.getAttempt());
        } else {
            log.info("No online rider for order {} within {} km (attempt {}/{}, retry in {}s)",
                    order.getId(), radiusKm, job.getAttempt() + 1, job.getMaxAttempts(), backoffSec);
            job.scheduleRetry(dbNow.plusSeconds(backoffSec), priority, nextRadius, "NO_RIDER_AVAILABLE", dbNow);
        }
        dispatchJobRepository.save(job);
        return StepResult.stop();
    }

    private List<ScoredCandidate> scoreCandidates(
            Order order,
            String orderCell,
            List<LocationStore.NearbyRider> nearby,
            SurgeService.SurgeSnapshot surge,
            Instant dbNow
    ) {
        if (nearby.isEmpty()) {
            return List.of();
        }
        List<String> ids = nearby.stream().map(LocationStore.NearbyRider::riderId).toList();
        Map<String, Rider> ridersById = riderRepository.findByIdIn(ids).stream()
                .collect(Collectors.toMap(Rider::getId, r -> r));

        Map<String, Long> pendingCounts = new HashMap<>();
        for (Object[] row : offerRepository.countActivePendingByRiderIds(ids, dbNow)) {
            pendingCounts.put((String) row[0], ((Number) row[1]).longValue());
        }

        // Preload active orders for riders carrying 1 order (batching evaluation — Bonus #1)
        List<String> busyIds = ridersById.values().stream()
                .filter(r -> r.getActiveOrders() == 1 && r.getMaxCapacity() >= 2)
                .map(Rider::getId)
                .toList();
        Map<String, List<Order>> activeOrdersByRider = busyIds.isEmpty()
                ? Map.of()
                : orderRepository.findActiveByAssignedRiderIds(busyIds).stream()
                        .collect(Collectors.groupingBy(Order::getAssignedRiderId));

        List<ScoredCandidate> scored = new ArrayList<>();
        double maxPickupKm = properties.dispatch().batchMaxPickupKm();
        double maxDetourKm = properties.dispatch().batchMaxDetourKm();

        for (LocationStore.NearbyRider nr : nearby) {
            Rider rider = ridersById.get(nr.riderId());
            if (rider == null) {
                continue;
            }
            long pending = pendingCounts.getOrDefault(rider.getId(), 0L);
            if (rider.getActiveOrders() + pending >= rider.getMaxCapacity()) {
                continue;
            }

            String riderCell = Geohash.encode(nr.lat(), nr.lng(), SurgeService.GEOHASH_PRECISION);
            double drainPenalty = SurgeService.drainPenaltyKm(orderCell, riderCell, surge);

            if (rider.getActiveOrders() == 0) {
                scored.add(new ScoredCandidate(
                        rider.getId(), nr.distanceKm(), nr.distanceKm() + drainPenalty,
                        false, null, null
                ));
            } else {
                List<Order> carrying = activeOrdersByRider.getOrDefault(rider.getId(), List.of());
                if (carrying.isEmpty()) {
                    continue;
                }
                Order existing = carrying.get(0);
                OptionalDouble detour = routeBatcher.evaluateDetourKm(
                        nr.lat(), nr.lng(), existing, order, maxPickupKm, maxDetourKm
                );
                if (detour.isPresent()) {
                    // Slight preference for free riders unless batched detour is very tight
                    double score = nr.distanceKm() + detour.getAsDouble() + 0.5 + drainPenalty;
                    scored.add(new ScoredCandidate(
                            rider.getId(), nr.distanceKm(), score,
                            true, existing.getId(), detour.getAsDouble()
                    ));
                }
            }
        }

        scored.sort(Comparator.comparingDouble(ScoredCandidate::score));
        return scored;
    }

    @Transactional(readOnly = true)
    public DispatchDtos.RiderOffersResponse getActiveOffersForRider(String riderId, JwtPrincipal principal) {
        authorizeRiderOrAdmin(riderId, principal);
        Instant dbNow = dbClock.now();
        List<DispatchOffer> pending = offerRepository.findActivePendingByRider(riderId, dbNow);
        Map<String, Order> ordersById = pending.isEmpty()
                ? Map.of()
                : orderRepository.findAllById(pending.stream().map(DispatchOffer::getOrderId).toList()).stream()
                        .collect(Collectors.toMap(Order::getId, o -> o));
        List<DispatchDtos.OfferSummary> list = pending.stream()
                .map(o -> {
                    Order ord = ordersById.get(o.getOrderId());
                    return new DispatchDtos.OfferSummary(
                            o.getId(), o.getOrderId(), o.getDistanceKm(), o.getExpiresAt(),
                            o.isBatched(), o.getBatchWithOrderId(), o.getDetourKm(),
                            ord != null ? new OrderDtos.Coordinates(ord.getPickupLat(), ord.getPickupLng()) : null,
                            ord != null ? new OrderDtos.Coordinates(ord.getDropLat(), ord.getDropLng()) : null,
                            ord != null ? ord.getRestaurantId() : null,
                            ord != null ? ord.getTotal() : null
                    );
                })
                .toList();
        return new DispatchDtos.RiderOffersResponse(list);
    }

    /**
     * Public accept facade: commits EXPIRED status changes even when rejecting with 409 OFFER_EXPIRED!
     * (Never throws inside the @Transactional method, avoiding rollback of the EXPIRED update.)
     */
    public DispatchDtos.AcceptOfferResponse acceptOffer(String riderId, String offerId, JwtPrincipal principal) {
        if (principal.role() != Role.RIDER || !riderId.equals(principal.actorId())) {
            throw new ApiException(ErrorCode.FORBIDDEN, "Only the offered rider can accept an offer");
        }
        AcceptOutcome outcome = requiresNewTx.execute(tx -> acceptOfferTx(riderId, offerId));
        if (outcome instanceof AcceptOutcome.Accepted accepted) {
            return accepted.response();
        }
        AcceptOutcome.Rejected rej = (AcceptOutcome.Rejected) outcome;
        throw new ApiException(rej.code(), rej.message());
    }

    private AcceptOutcome acceptOfferTx(String riderId, String offerId) {
        // Scalar projection lookup (NO entity cached in Hibernate L1!) to discover orderId
        // so we always acquire locks in strict global order: orders -> riders -> dispatch_offers
        DispatchOfferRepository.OfferPreview preview = offerRepository.findPreviewById(offerId).orElse(null);
        if (preview == null) {
            return new AcceptOutcome.Rejected(ErrorCode.NOT_FOUND, "Offer not found: " + offerId);
        }
        if (!preview.riderId().equals(riderId)) {
            return new AcceptOutcome.Rejected(ErrorCode.FORBIDDEN, "Offer does not belong to rider " + riderId);
        }

        // LOCK 1: orders -> LOCK 2: riders -> LOCK 3: dispatch_offers (fresh DB state guaranteed!)
        Order order = orderRepository.findByIdForUpdate(preview.orderId()).orElse(null);
        Rider rider = riderRepository.findByIdForUpdate(riderId).orElse(null);
        DispatchOffer offer = offerRepository.findByIdForUpdate(offerId).orElse(null);
        if (order == null || rider == null || offer == null) {
            return new AcceptOutcome.Rejected(ErrorCode.NOT_FOUND, "Offer, order, or rider not found");
        }

        Instant dbNow = dbClock.now();

        if (!offer.getRiderId().equals(riderId)) {
            return new AcceptOutcome.Rejected(ErrorCode.FORBIDDEN, "Offer does not belong to rider " + riderId);
        }
        if (offer.getStatus() == DispatchOfferStatus.EXPIRED) {
            return new AcceptOutcome.Rejected(ErrorCode.OFFER_EXPIRED, "Offer has already expired");
        }
        if (offer.getStatus() != DispatchOfferStatus.PENDING) {
            return new AcceptOutcome.Rejected(ErrorCode.CONFLICT, "Offer is no longer pending (status: " + offer.getStatus() + ")");
        }

        // Authoritative DB clock expiry check (catches late accepts even before the reaper job runs!)
        if (!dbNow.isBefore(offer.getExpiresAt())) {
            offer.expire(dbNow);
            offerRepository.saveAndFlush(offer);
            dispatchJobRepository.findByOrderId(order.getId()).ifPresent(job -> {
                if (job.getStatus() == DispatchJobStatus.WAITING_OFFER || job.getStatus() == DispatchJobStatus.PENDING) {
                    job.wakeUp(dbNow);
                    dispatchJobRepository.save(job);
                }
            });
            orderEventRepository.save(new OrderEvent(
                    IdGenerator.next("evt"), order.getId(), order.getStatus(), order.getStatus(),
                    riderId, Role.RIDER.name(), "OFFER_EXPIRED_LATE_ACCEPT",
                    "{\"offer_id\":\"" + offerId + "\"}", dbNow
            ));
            String orderId = order.getId();
            afterCommit(() -> eventPublisher.publishEvent(new OrderReadyEvent(orderId)));
            return new AcceptOutcome.Rejected(ErrorCode.OFFER_EXPIRED, "Offer expired at " + offer.getExpiresAt());
        }

        if (order.getStatus() != OrderStatus.READY) {
            offer.cancel(dbNow);
            offerRepository.saveAndFlush(offer);
            return new AcceptOutcome.Rejected(ErrorCode.INVALID_STATE_TRANSITION,
                    "Order is no longer READY (status: " + order.getStatus() + ")");
        }
        if (order.getAssignedRiderId() != null) {
            offer.supersede(dbNow);
            offerRepository.saveAndFlush(offer);
            return new AcceptOutcome.Rejected(ErrorCode.ORDER_ALREADY_ASSIGNED, "Order is already assigned to another rider");
        }
        if (rider.getActiveOrders() >= rider.getMaxCapacity()) {
            return new AcceptOutcome.Rejected(ErrorCode.RIDER_AT_CAPACITY,
                    "Rider is already at maximum capacity (" + rider.getMaxCapacity() + ")");
        }

        // Atomic assignment commit
        offer.accept(dbNow);
        offerRepository.saveAndFlush(offer);

        // Supersede any other pending offers defensively (DB unique index already prevents >1)
        for (DispatchOffer other : offerRepository.findPendingByOrderIdForUpdate(order.getId())) {
            if (!other.getId().equals(offer.getId())) {
                other.supersede(dbNow);
                offerRepository.save(other);
            }
        }

        order.setAssignedRiderId(riderId);
        order.setAssignedAt(dbNow);
        orderRepository.save(order);

        rider.setActiveOrders(rider.getActiveOrders() + 1);
        rider.setUpdatedAt(dbNow);
        riderRepository.save(rider);

        dispatchJobRepository.findByOrderId(order.getId()).ifPresent(job -> {
            job.setStatus(DispatchJobStatus.DONE, dbNow);
            dispatchJobRepository.save(job);
        });

        orderEventRepository.save(new OrderEvent(
                IdGenerator.next("evt"), order.getId(), OrderStatus.READY, OrderStatus.READY,
                riderId, Role.RIDER.name(), "ORDER_ASSIGNED",
                "{\"offer_id\":\"" + offerId + "\",\"rider_id\":\"" + riderId
                        + "\",\"batched\":" + offer.isBatched() + "}",
                dbNow
        ));

        String orderId = order.getId();
        OrderAssignedEvent assignedEvt = new OrderAssignedEvent(
                orderId, riderId, offerId, offer.isBatched(), offer.getBatchWithOrderId(), offer.getDetourKm(), dbNow
        );
        afterCommit(() -> {
            locationStore.addActiveOrder(riderId, orderId);
            eventPublisher.publishEvent(assignedEvt);
        });

        return new AcceptOutcome.Accepted(new DispatchDtos.AcceptOfferResponse(
                offerId, orderId, riderId, "ACCEPTED",
                rider.getActiveOrders(), rider.getMaxCapacity(),
                offer.isBatched(), offer.getBatchWithOrderId(), offer.getDetourKm(), dbNow
        ));
    }

    @Transactional
    public DispatchDtos.RejectOfferResponse rejectOffer(String riderId, String offerId, JwtPrincipal principal) {
        if (principal.role() != Role.RIDER || !riderId.equals(principal.actorId())) {
            throw new ApiException(ErrorCode.FORBIDDEN, "Only the offered rider can reject an offer");
        }
        DispatchOfferRepository.OfferPreview preview = offerRepository.findPreviewById(offerId)
                .orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND, "Offer not found: " + offerId));
        if (!preview.riderId().equals(riderId)) {
            throw new ApiException(ErrorCode.FORBIDDEN, "Offer does not belong to rider " + riderId);
        }

        Order order = orderRepository.findByIdForUpdate(preview.orderId())
                .orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND, "Order not found"));
        DispatchOffer offer = offerRepository.findByIdForUpdate(offerId)
                .orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND, "Offer not found"));
        Instant dbNow = dbClock.now();
        if (offer.getStatus() != DispatchOfferStatus.PENDING) {
            throw new ApiException(ErrorCode.CONFLICT, "Offer is not pending (status: " + offer.getStatus() + ")");
        }

        offer.reject(dbNow);
        offerRepository.saveAndFlush(offer);

        dispatchJobRepository.findByOrderId(order.getId()).ifPresent(job -> {
            if (job.getStatus() == DispatchJobStatus.WAITING_OFFER || job.getStatus() == DispatchJobStatus.PENDING) {
                job.wakeUp(dbNow);
                dispatchJobRepository.save(job);
            }
        });
        String orderId = order.getId();
        afterCommit(() -> eventPublisher.publishEvent(new OrderReadyEvent(orderId)));

        return new DispatchDtos.RejectOfferResponse(offerId, orderId, "REJECTED");
    }

    private void expirePendingOffersForOrder(String orderId, DispatchOfferStatus targetStatus, Instant now) {
        List<DispatchOffer> pending = offerRepository.findPendingByOrderIdForUpdate(orderId);
        for (DispatchOffer offer : pending) {
            if (targetStatus == DispatchOfferStatus.CANCELLED) {
                offer.cancel(now);
            } else {
                offer.supersede(now);
            }
            offerRepository.saveAndFlush(offer);
        }
    }

    private void authorizeRiderOrAdmin(String riderId, JwtPrincipal principal) {
        if (principal.role() != Role.ADMIN && (principal.role() != Role.RIDER || !riderId.equals(principal.actorId()))) {
            throw new ApiException(ErrorCode.FORBIDDEN, "You can only view your own offers");
        }
    }

    private static double radiusForAttempt(int attempt, double initialKm) {
        int tier = Math.min(attempt, RADIUS_TIERS_KM.length - 1);
        return Math.max(initialKm, RADIUS_TIERS_KM[tier]);
    }

    private static double round2(double v) {
        return Math.round(v * 100.0) / 100.0;
    }

    private static void afterCommit(Runnable task) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    task.run();
                }
            });
        } else {
            task.run();
        }
    }
}
