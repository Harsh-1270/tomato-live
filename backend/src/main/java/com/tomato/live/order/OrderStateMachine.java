package com.tomato.live.order;

import com.tomato.live.auth.Role;
import com.tomato.live.common.error.ApiException;
import com.tomato.live.common.error.ErrorCode;

import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;

/**
 * Pure, unit-testable order state machine enforcing legal transitions,
 * role authorization, and the payment gate (M2 + M6).
 */
public final class OrderStateMachine {

    private static final Map<OrderStatus, Set<OrderStatus>> ALLOWED_TRANSITIONS = new EnumMap<>(OrderStatus.class);

    static {
        ALLOWED_TRANSITIONS.put(OrderStatus.PLACED, EnumSet.of(OrderStatus.ACCEPTED, OrderStatus.CANCELLED));
        ALLOWED_TRANSITIONS.put(OrderStatus.ACCEPTED, EnumSet.of(OrderStatus.READY, OrderStatus.CANCELLED));
        ALLOWED_TRANSITIONS.put(OrderStatus.READY, EnumSet.of(OrderStatus.PICKED_UP, OrderStatus.CANCELLED));
        ALLOWED_TRANSITIONS.put(OrderStatus.PICKED_UP, EnumSet.of(OrderStatus.DELIVERED));
        ALLOWED_TRANSITIONS.put(OrderStatus.DELIVERED, EnumSet.noneOf(OrderStatus.class));
        ALLOWED_TRANSITIONS.put(OrderStatus.CANCELLED, EnumSet.noneOf(OrderStatus.class));
    }

    private OrderStateMachine() {}

    public static void validateTransition(
            Order order,
            OrderStatus target,
            String actorId,
            Role actorRole
    ) {
        OrderStatus current = order.getStatus();

        if (!ALLOWED_TRANSITIONS.getOrDefault(current, Set.of()).contains(target)) {
            throw new ApiException(
                    ErrorCode.INVALID_STATE_TRANSITION,
                    "Illegal transition from " + current + " to " + target
            );
        }

        // M6: PLACED -> ACCEPTED is strictly gated by a verified payment.succeeded webhook
        if (current == OrderStatus.PLACED && target == OrderStatus.ACCEPTED) {
            if (order.getPaymentStatus() != PaymentStatus.PAID) {
                throw new ApiException(
                        ErrorCode.PAYMENT_REQUIRED,
                        "Order cannot be accepted before payment succeeds"
                );
            }
            if (actorRole != Role.ADMIN) {
                throw new ApiException(
                        ErrorCode.FORBIDDEN,
                        "Order acceptance happens automatically via payment webhook"
                );
            }
            return;
        }

        switch (target) {
            case READY -> requireRestaurantOwnerOrAdmin(order, actorId, actorRole);
            case PICKED_UP -> {
                requireAssignedRiderOrAdmin(order, actorId, actorRole);
                if (order.getAssignedRiderId() == null) {
                    throw new ApiException(
                            ErrorCode.INVALID_STATE_TRANSITION,
                            "Order cannot be picked up before a rider is assigned"
                    );
                }
            }
            case DELIVERED -> requireAssignedRiderOrAdmin(order, actorId, actorRole);
            case CANCELLED -> validateCancelPermission(order, current, actorId, actorRole);
            default -> throw new ApiException(
                    ErrorCode.INVALID_STATE_TRANSITION,
                    "Unsupported target status: " + target
            );
        }
    }

    public static void validatePaymentAccept(Order order) {
        if (order.getStatus() != OrderStatus.PLACED) {
            throw new ApiException(
                    ErrorCode.INVALID_STATE_TRANSITION,
                    "Payment webhook can only accept an order in PLACED status, found: " + order.getStatus()
            );
        }
    }

    private static void requireRestaurantOwnerOrAdmin(Order order, String actorId, Role actorRole) {
        if (actorRole == Role.ADMIN) {
            return;
        }
        if (actorRole != Role.RESTAURANT || !order.getRestaurantId().equals(actorId)) {
            throw new ApiException(ErrorCode.FORBIDDEN, "Only the order's restaurant or admin can mark it READY");
        }
    }

    private static void requireAssignedRiderOrAdmin(Order order, String actorId, Role actorRole) {
        if (actorRole == Role.ADMIN) {
            return;
        }
        if (actorRole != Role.RIDER || order.getAssignedRiderId() == null || !order.getAssignedRiderId().equals(actorId)) {
            throw new ApiException(ErrorCode.FORBIDDEN, "Only the assigned rider or admin can update delivery status");
        }
    }

    private static void validateCancelPermission(Order order, OrderStatus current, String actorId, Role actorRole) {
        if (actorRole == Role.ADMIN) {
            return;
        }
        if (current == OrderStatus.PLACED || current == OrderStatus.ACCEPTED) {
            boolean isCustomerOwner = actorRole == Role.CUSTOMER && order.getCustomerId().equals(actorId);
            boolean isRestaurantOwner = actorRole == Role.RESTAURANT && order.getRestaurantId().equals(actorId);
            if (!isCustomerOwner && !isRestaurantOwner) {
                throw new ApiException(ErrorCode.FORBIDDEN, "Only the customer, restaurant, or admin can cancel this order");
            }
            return;
        }
        if (current == OrderStatus.READY) {
            if (actorRole != Role.RESTAURANT || !order.getRestaurantId().equals(actorId)) {
                throw new ApiException(ErrorCode.FORBIDDEN, "Once READY, only the restaurant or admin can cancel this order");
            }
        }
    }
}
