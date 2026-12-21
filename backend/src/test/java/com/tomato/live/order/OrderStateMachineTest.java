package com.tomato.live.order;

import com.tomato.live.auth.Role;
import com.tomato.live.common.error.ApiException;
import com.tomato.live.common.error.ErrorCode;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;

import static org.junit.jupiter.api.Assertions.*;

class OrderStateMachineTest {

    private Order sampleOrder() {
        return new Order(
                "ord_1", "cus_1", "rst_1", new BigDecimal("250.00"), "[]",
                12.97, 77.59, 12.98, 77.60, 10, null, Instant.now()
        );
    }

    @Test
    void rejectsManualAcceptBeforePayment() {
        Order order = sampleOrder();
        ApiException ex = assertThrows(ApiException.class,
                () -> OrderStateMachine.validateTransition(order, OrderStatus.ACCEPTED, "rst_1", Role.RESTAURANT));
        assertEquals(ErrorCode.PAYMENT_REQUIRED, ex.getCode());
    }

    @Test
    void rejectsSkippingAcceptedToReady() {
        Order order = sampleOrder();
        ApiException ex = assertThrows(ApiException.class,
                () -> OrderStateMachine.validateTransition(order, OrderStatus.READY, "rst_1", Role.RESTAURANT));
        assertEquals(ErrorCode.INVALID_STATE_TRANSITION, ex.getCode());
    }

    @Test
    void rejectsPlacedToDelivered() {
        Order order = sampleOrder();
        ApiException ex = assertThrows(ApiException.class,
                () -> OrderStateMachine.validateTransition(order, OrderStatus.DELIVERED, "rid_1", Role.RIDER));
        assertEquals(ErrorCode.INVALID_STATE_TRANSITION, ex.getCode());
    }

    @Test
    void allowsOnlyOwningRestaurantOrAdminToMarkReady() {
        Order order = sampleOrder();
        order.markAccepted(Instant.now());

        assertDoesNotThrow(() -> OrderStateMachine.validateTransition(order, OrderStatus.READY, "rst_1", Role.RESTAURANT));
        assertDoesNotThrow(() -> OrderStateMachine.validateTransition(order, OrderStatus.READY, "adm_1", Role.ADMIN));

        ApiException wrongRest = assertThrows(ApiException.class,
                () -> OrderStateMachine.validateTransition(order, OrderStatus.READY, "rst_other", Role.RESTAURANT));
        assertEquals(ErrorCode.FORBIDDEN, wrongRest.getCode());

        ApiException customer = assertThrows(ApiException.class,
                () -> OrderStateMachine.validateTransition(order, OrderStatus.READY, "cus_1", Role.CUSTOMER));
        assertEquals(ErrorCode.FORBIDDEN, customer.getCode());
    }

    @Test
    void requiresAssignedRiderForPickupAndDelivery() {
        Order order = sampleOrder();
        order.markAccepted(Instant.now());
        order.markReady(Instant.now());

        // No rider assigned yet
        ApiException unassigned = assertThrows(ApiException.class,
                () -> OrderStateMachine.validateTransition(order, OrderStatus.PICKED_UP, "adm_1", Role.ADMIN));
        assertEquals(ErrorCode.INVALID_STATE_TRANSITION, unassigned.getCode());

        order.setAssignedRiderId("rid_1");
        ApiException wrongRider = assertThrows(ApiException.class,
                () -> OrderStateMachine.validateTransition(order, OrderStatus.PICKED_UP, "rid_2", Role.RIDER));
        assertEquals(ErrorCode.FORBIDDEN, wrongRider.getCode());

        assertDoesNotThrow(() -> OrderStateMachine.validateTransition(order, OrderStatus.PICKED_UP, "rid_1", Role.RIDER));
        order.markPickedUp(Instant.now());
        assertDoesNotThrow(() -> OrderStateMachine.validateTransition(order, OrderStatus.DELIVERED, "rid_1", Role.RIDER));
    }

    @Test
    void enforcesCancellationRulesAndImmutableTerminals() {
        Order placed = sampleOrder();
        assertDoesNotThrow(() -> OrderStateMachine.validateTransition(placed, OrderStatus.CANCELLED, "cus_1", Role.CUSTOMER));
        assertThrows(ApiException.class,
                () -> OrderStateMachine.validateTransition(placed, OrderStatus.CANCELLED, "cus_other", Role.CUSTOMER));

        Order ready = sampleOrder();
        ready.markAccepted(Instant.now());
        ready.markReady(Instant.now());
        assertThrows(ApiException.class,
                () -> OrderStateMachine.validateTransition(ready, OrderStatus.CANCELLED, "cus_1", Role.CUSTOMER));
        assertDoesNotThrow(() -> OrderStateMachine.validateTransition(ready, OrderStatus.CANCELLED, "rst_1", Role.RESTAURANT));

        Order pickedUp = sampleOrder();
        pickedUp.markAccepted(Instant.now());
        pickedUp.markReady(Instant.now());
        pickedUp.setAssignedRiderId("rid_1");
        pickedUp.markPickedUp(Instant.now());
        assertThrows(ApiException.class,
                () -> OrderStateMachine.validateTransition(pickedUp, OrderStatus.CANCELLED, "adm_1", Role.ADMIN));

        pickedUp.markDelivered(Instant.now());
        assertThrows(ApiException.class,
                () -> OrderStateMachine.validateTransition(pickedUp, OrderStatus.CANCELLED, "adm_1", Role.ADMIN));
        assertThrows(ApiException.class,
                () -> OrderStateMachine.validateTransition(pickedUp, OrderStatus.READY, "adm_1", Role.ADMIN));
    }
}
