package com.tomato.live.order;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tomato.live.auth.*;
import com.tomato.live.common.AppProperties;
import com.tomato.live.common.GeoUtils;
import com.tomato.live.common.IdGenerator;
import com.tomato.live.common.error.ApiException;
import com.tomato.live.common.error.ErrorCode;
import com.tomato.live.common.security.JwtPrincipal;
import com.tomato.live.dispatch.DispatchOffer;
import com.tomato.live.dispatch.DispatchOfferRepository;
import com.tomato.live.dispatch.OrderReadyEvent;
import com.tomato.live.location.LocationStore;
import com.tomato.live.tracking.EtaCalculator;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Instant;
import java.util.*;

@Service
public class OrderService {

    private static final double DEFAULT_DROP_OFFSET_METERS = 900.0;
    private static final int DEFAULT_PREP_MINUTES = 10;

    private final OrderRepository orderRepository;
    private final OrderEventRepository orderEventRepository;
    private final IdempotencyKeyRepository idempotencyKeyRepository;
    private final DispatchJobRepository dispatchJobRepository;
    private final DispatchOfferRepository dispatchOfferRepository;
    private final ActorRepository actorRepository;
    private final RiderRepository riderRepository;
    private final LocationStore locationStore;
    private final EtaCalculator etaCalculator;
    private final ApplicationEventPublisher eventPublisher;
    private final ObjectMapper objectMapper;
    private final AppProperties properties;
    private final Clock clock;
    private final TransactionTemplate requiresNewTx;

    public OrderService(
            OrderRepository orderRepository,
            OrderEventRepository orderEventRepository,
            IdempotencyKeyRepository idempotencyKeyRepository,
            DispatchJobRepository dispatchJobRepository,
            DispatchOfferRepository dispatchOfferRepository,
            ActorRepository actorRepository,
            RiderRepository riderRepository,
            LocationStore locationStore,
            EtaCalculator etaCalculator,
            ApplicationEventPublisher eventPublisher,
            ObjectMapper objectMapper,
            AppProperties properties,
            Clock clock,
            PlatformTransactionManager txManager
    ) {
        this.orderRepository = orderRepository;
        this.orderEventRepository = orderEventRepository;
        this.idempotencyKeyRepository = idempotencyKeyRepository;
        this.dispatchJobRepository = dispatchJobRepository;
        this.dispatchOfferRepository = dispatchOfferRepository;
        this.actorRepository = actorRepository;
        this.riderRepository = riderRepository;
        this.locationStore = locationStore;
        this.etaCalculator = etaCalculator;
        this.eventPublisher = eventPublisher;
        this.objectMapper = objectMapper;
        this.properties = properties;
        this.clock = clock;
        this.requiresNewTx = new TransactionTemplate(txManager);
        this.requiresNewTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    public OrderDtos.CreateOrderResult createOrder(
            JwtPrincipal principal,
            String rawIdempotencyKey,
            OrderDtos.CreateOrderRequest req
    ) {
        if (principal.role() != Role.CUSTOMER && principal.role() != Role.ADMIN) {
            throw new ApiException(ErrorCode.FORBIDDEN, "Only customers can place orders");
        }
        String key = rawIdempotencyKey == null ? "" : rawIdempotencyKey.trim();
        if (key.isEmpty() || key.length() > 255) {
            throw new ApiException(ErrorCode.MISSING_HEADER, "Idempotency-Key header is required (1-255 chars)");
        }

        List<OrderDtos.OrderItem> items = req.items() == null ? List.of() : req.items();
        BigDecimal total = resolveAndValidateTotal(items, req.total());
        validateDropCoords(req.dropLat(), req.dropLng());
        String requestHash = hashCreateRequest(req.restaurantId(), items, total, req.dropLat(), req.dropLng(), req.prepTimeMinutes(), req.notes());

        // Fast path: check existing idempotency record
        Optional<OrderDtos.CreateOrderResult> existing = findReplay(principal.actorId(), key, requestHash);
        if (existing.isPresent()) {
            return existing.get();
        }

        try {
            return requiresNewTx.execute(status -> createOrderInner(principal, key, requestHash, req, items, total));
        } catch (DataIntegrityViolationException ex) {
            // Concurrent duplicate request with identical Idempotency-Key lost the UNIQUE race
            return findReplay(principal.actorId(), key, requestHash)
                    .orElseThrow(() -> ex);
        }
    }

    private OrderDtos.CreateOrderResult createOrderInner(
            JwtPrincipal principal,
            String key,
            String requestHash,
            OrderDtos.CreateOrderRequest req,
            List<OrderDtos.OrderItem> items,
            BigDecimal total
    ) {
        Actor restaurant = actorRepository.findById(req.restaurantId())
                .filter(a -> a.getRole() == Role.RESTAURANT)
                .orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND, "Restaurant not found: " + req.restaurantId()));

        double pickupLat = restaurant.getLat() != null ? restaurant.getLat() : 12.9716;
        double pickupLng = restaurant.getLng() != null ? restaurant.getLng() : 77.5946;
        double dropLat;
        double dropLng;
        if (req.dropLat() != null && req.dropLng() != null) {
            dropLat = req.dropLat();
            dropLng = req.dropLng();
        } else {
            double[] offset = GeoUtils.offsetMeters(pickupLat, pickupLng, DEFAULT_DROP_OFFSET_METERS, 45.0);
            dropLat = offset[0];
            dropLng = offset[1];
        }

        Instant now = Instant.now(clock);
        String orderId = IdGenerator.next("ord");
        int prepMinutes = req.prepTimeMinutes() != null ? req.prepTimeMinutes() : DEFAULT_PREP_MINUTES;

        Order order = new Order(
                orderId,
                principal.actorId(),
                restaurant.getId(),
                total,
                toJson(items),
                pickupLat,
                pickupLng,
                dropLat,
                dropLng,
                prepMinutes,
                req.notes(),
                now
        );
        orderRepository.save(order);

        orderEventRepository.save(new OrderEvent(
                IdGenerator.next("evt"),
                orderId,
                null,
                OrderStatus.PLACED,
                principal.actorId(),
                principal.role().name(),
                "ORDER_PLACED",
                "{\"total\":\"" + total.toPlainString() + "\"}",
                now
        ));

        OrderDtos.OrderResponse response = toResponse(order);
        idempotencyKeyRepository.saveAndFlush(new IdempotencyKey(
                IdGenerator.next("idm"),
                principal.actorId(),
                key,
                requestHash,
                orderId,
                HttpStatus.CREATED.value(),
                toJson(response),
                now
        ));

        return new OrderDtos.CreateOrderResult(response, HttpStatus.CREATED.value(), false);
    }

    @Transactional(readOnly = true)
    public OrderDtos.OrderResponse getOrder(String orderId, JwtPrincipal principal) {
        Order order = orderRepository.findById(orderId)
                .orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND, "Order not found: " + orderId));
        authorizeRead(order, principal);
        return toResponse(order);
    }

    @Transactional(readOnly = true)
    public List<OrderDtos.OrderResponse> listMyOrders(JwtPrincipal principal) {
        List<Order> orders = switch (principal.role()) {
            case ADMIN -> orderRepository.findTop100ByOrderByCreatedAtDesc();
            case CUSTOMER -> orderRepository.findByCustomerIdOrderByCreatedAtDesc(principal.actorId());
            case RESTAURANT -> orderRepository.findByRestaurantIdOrderByCreatedAtDesc(principal.actorId());
            case RIDER -> orderRepository.findByAssignedRiderIdOrderByUpdatedAtDesc(principal.actorId());
        };
        return orders.stream().map(this::toResponse).toList();
    }

    /**
     * Global lock order: orders -> riders -> dispatch_offers (prevents deadlocks permanently).
     */
    @Transactional
    public OrderDtos.OrderResponse updateStatus(String orderId, OrderStatus targetStatus, JwtPrincipal principal) {
        Order order = orderRepository.findByIdForUpdate(orderId)
                .orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND, "Order not found: " + orderId));

        OrderStatus previous = order.getStatus();
        OrderStateMachine.validateTransition(order, targetStatus, principal.actorId(), principal.role());

        Instant now = Instant.now(clock);
        switch (targetStatus) {
            case ACCEPTED -> order.markAccepted(now);
            case READY -> {
                order.markReady(now);
                // Transactional outbox: order status change & dispatch job commit atomically
                if (dispatchJobRepository.findByOrderId(orderId).isEmpty()) {
                    dispatchJobRepository.save(new DispatchJob(
                            IdGenerator.next("job"),
                            orderId,
                            properties.dispatch().maxAttempts(),
                            properties.dispatch().initialRadiusKm(),
                            now
                    ));
                }
                // Wake-up doorbell fires strictly AFTER transaction commits (DispatchWorker)
                eventPublisher.publishEvent(new OrderReadyEvent(orderId));
            }
            case PICKED_UP -> order.markPickedUp(now);
            case DELIVERED -> {
                order.markDelivered(now);
                releaseAssignedRiderCapacity(order, now);
            }
            case CANCELLED -> {
                order.markCancelled(now);
                dispatchJobRepository.findByOrderId(orderId).ifPresent(job -> {
                    if (job.getStatus() == DispatchJobStatus.PENDING || job.getStatus() == DispatchJobStatus.WAITING_OFFER) {
                        job.setStatus(DispatchJobStatus.CANCELLED, now);
                    }
                });
                if (previous == OrderStatus.READY) {
                    releaseAssignedRiderCapacity(order, now);
                    // Cancel any active pending dispatch offers for this order (order->riders->offers lock order)
                    for (DispatchOffer offer : dispatchOfferRepository.findPendingByOrderIdForUpdate(orderId)) {
                        offer.cancel(now);
                        dispatchOfferRepository.saveAndFlush(offer);
                    }
                }
            }
            default -> throw new ApiException(ErrorCode.INVALID_STATE_TRANSITION, "Unsupported target status: " + targetStatus);
        }

        orderRepository.save(order);
        orderEventRepository.save(new OrderEvent(
                IdGenerator.next("evt"),
                orderId,
                previous,
                targetStatus,
                principal.actorId(),
                principal.role().name(),
                "ORDER_" + targetStatus.name(),
                "{}",
                now
        ));

        OrderStatusChangedEvent statusEvt = new OrderStatusChangedEvent(orderId, previous, targetStatus, order.getAssignedRiderId(), now);
        afterCommit(() -> eventPublisher.publishEvent(statusEvt));

        return toResponse(order);
    }

    /**
     * Atomically transitions PLACED -> ACCEPTED inside the caller's payment webhook transaction.
     */
    @Transactional
    public Order acceptPaidOrder(String orderId, String eventId, BigDecimal amount, Instant now) {
        Order order = orderRepository.findByIdForUpdate(orderId)
                .orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND, "Order not found: " + orderId));

        if (amount.compareTo(order.getTotal()) != 0) {
            throw new ApiException(
                    ErrorCode.AMOUNT_MISMATCH,
                    "Webhook amount " + amount.toPlainString() + " does not match order total " + order.getTotal().toPlainString()
            );
        }

        OrderStateMachine.validatePaymentAccept(order);
        order.markAccepted(now);
        orderRepository.save(order);

        orderEventRepository.save(new OrderEvent(
                IdGenerator.next("evt"),
                orderId,
                OrderStatus.PLACED,
                OrderStatus.ACCEPTED,
                "payment_webhook",
                "SYSTEM",
                "PAYMENT_SUCCEEDED",
                "{\"event_id\":\"" + escapeJson(eventId) + "\",\"amount\":\"" + amount.toPlainString() + "\"}",
                now
        ));
        OrderStatusChangedEvent statusEvt = new OrderStatusChangedEvent(orderId, OrderStatus.PLACED, OrderStatus.ACCEPTED, null, now);
        afterCommit(() -> eventPublisher.publishEvent(statusEvt));
        return order;
    }

    private void releaseAssignedRiderCapacity(Order order, Instant now) {
        String riderId = order.getAssignedRiderId();
        if (riderId == null) {
            return;
        }
        riderRepository.findByIdForUpdate(riderId).ifPresent(rider -> {
            if (rider.getActiveOrders() > 0) {
                rider.setActiveOrders(rider.getActiveOrders() - 1);
                rider.setUpdatedAt(now);
                riderRepository.save(rider);
            }
        });
        String orderId = order.getId();
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    locationStore.removeActiveOrder(riderId, orderId);
                }
            });
        } else {
            locationStore.removeActiveOrder(riderId, orderId);
        }
    }

    private Optional<OrderDtos.CreateOrderResult> findReplay(String actorId, String key, String requestHash) {
        return idempotencyKeyRepository.findByActorIdAndIdempotencyKey(actorId, key)
                .map(saved -> {
                    if (!saved.getRequestHash().equals(requestHash)) {
                        throw new ApiException(
                                ErrorCode.IDEMPOTENCY_KEY_REUSED,
                                "Idempotency-Key was already used with a different request payload"
                        );
                    }
                    OrderDtos.OrderResponse body = fromJson(saved.getResponseBody(), OrderDtos.OrderResponse.class);
                    return new OrderDtos.CreateOrderResult(body, saved.getResponseStatus(), true);
                });
    }

    private void authorizeRead(Order order, JwtPrincipal principal) {
        if (principal.role() == Role.ADMIN) {
            return;
        }
        boolean allowed = order.getCustomerId().equals(principal.actorId())
                || order.getRestaurantId().equals(principal.actorId())
                || (order.getAssignedRiderId() != null && order.getAssignedRiderId().equals(principal.actorId()));
        if (!allowed) {
            throw new ApiException(ErrorCode.FORBIDDEN, "You do not have permission to view this order");
        }
    }

    private BigDecimal resolveAndValidateTotal(List<OrderDtos.OrderItem> items, BigDecimal explicitTotal) {
        BigDecimal computed = null;
        if (!items.isEmpty()) {
            computed = items.stream()
                    .map(i -> i.price().multiply(BigDecimal.valueOf(i.quantity())))
                    .reduce(BigDecimal.ZERO, BigDecimal::add)
                    .setScale(2, RoundingMode.HALF_UP);
        }
        if (explicitTotal == null && computed == null) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "Either total or a non-empty items list is required");
        }
        if (explicitTotal != null) {
            BigDecimal scaled = explicitTotal.setScale(2, RoundingMode.HALF_UP);
            if (computed != null && scaled.compareTo(computed) != 0) {
                throw new ApiException(
                        ErrorCode.AMOUNT_MISMATCH,
                        "Provided total " + scaled.toPlainString() + " does not match items sum " + computed.toPlainString()
                );
            }
            return scaled;
        }
        return computed;
    }

    private void validateDropCoords(Double dropLat, Double dropLng) {
        if ((dropLat == null) != (dropLng == null)) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "Both drop_lat and drop_lng must be provided together");
        }
    }

    String hashCreateRequest(
            String restaurantId,
            List<OrderDtos.OrderItem> items,
            BigDecimal total,
            Double dropLat,
            Double dropLng,
            Integer prepTimeMinutes,
            String notes
    ) {
        Map<String, Object> canonical = new LinkedHashMap<>();
        canonical.put("restaurant_id", restaurantId);
        canonical.put("total", total.setScale(2, RoundingMode.HALF_UP).toPlainString());
        canonical.put("items", items.stream()
                .map(i -> Map.of(
                        "name", i.name().trim(),
                        "quantity", i.quantity(),
                        "price", i.price().setScale(2, RoundingMode.HALF_UP).toPlainString()
                ))
                .toList());
        canonical.put("drop_lat", dropLat);
        canonical.put("drop_lng", dropLng);
        canonical.put("prep_time_minutes", prepTimeMinutes != null ? prepTimeMinutes : DEFAULT_PREP_MINUTES);
        canonical.put("notes", notes == null ? "" : notes.trim());
        return sha256Hex(toJson(canonical));
    }

    public static String sha256Hex(String input) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(md.digest(input.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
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

    public OrderDtos.OrderResponse toResponse(Order o) {
        List<OrderDtos.OrderItem> items = readItems(o.getItemsJson());
        LocationStore.RiderLocation loc = o.getAssignedRiderId() != null
                ? locationStore.getRiderLocation(o.getAssignedRiderId()).orElse(null)
                : null;
        int etaSec = etaCalculator.estimate(o, loc, Instant.now(clock)).etaSeconds();
        return new OrderDtos.OrderResponse(
                o.getId(),
                o.getStatus(),
                o.getPaymentStatus(),
                o.getTotal(),
                o.getCustomerId(),
                o.getRestaurantId(),
                o.getAssignedRiderId(),
                items,
                new OrderDtos.Coordinates(o.getPickupLat(), o.getPickupLng()),
                new OrderDtos.Coordinates(o.getDropLat(), o.getDropLng()),
                loc != null ? new OrderDtos.Coordinates(loc.lat(), loc.lng()) : null,
                o.getPrepTimeMinutes(),
                o.getNotes(),
                etaSec,
                o.getPlacedAt(),
                o.getAcceptedAt(),
                o.getReadyAt(),
                o.getAssignedAt(),
                o.getPickedUpAt(),
                o.getDeliveredAt(),
                o.getCancelledAt(),
                o.getCreatedAt(),
                o.getUpdatedAt()
        );
    }

    private List<OrderDtos.OrderItem> readItems(String json) {
        try {
            return objectMapper.readValue(json, new TypeReference<>() {});
        } catch (JsonProcessingException e) {
            return List.of();
        }
    }

    private String toJson(Object obj) {
        try {
            return objectMapper.writeValueAsString(obj);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("JSON serialization failed", e);
        }
    }

    private <T> T fromJson(String json, Class<T> type) {
        try {
            return objectMapper.readValue(json, type);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("JSON deserialization failed", e);
        }
    }

    private String escapeJson(String s) {
        return s.replace("\\", "\\\\").replace("\"", "\\\"");
    }
}
