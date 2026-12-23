package com.tomato.live.order;

import com.tomato.live.common.security.JwtPrincipal;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/orders")
@Tag(name = "Orders", description = "Idempotent order creation, lookup, and state-machine transitions")
public class OrderController {

    private final OrderService orderService;

    public OrderController(OrderService orderService) {
        this.orderService = orderService;
    }

    @GetMapping
    @Operation(summary = "List orders scoped to the authenticated actor's role")
    public ResponseEntity<List<OrderDtos.OrderResponse>> listOrders(
            @AuthenticationPrincipal JwtPrincipal principal
    ) {
        return ResponseEntity.ok(orderService.listMyOrders(principal));
    }

    @PostMapping
    @Operation(summary = "Create an order (requires Idempotency-Key header)")
    public ResponseEntity<OrderDtos.OrderResponse> createOrder(
            @AuthenticationPrincipal JwtPrincipal principal,
            @Parameter(description = "Unique idempotency key per client order attempt", required = true)
            @RequestHeader(value = "Idempotency-Key") String idempotencyKey,
            @Valid @RequestBody OrderDtos.CreateOrderRequest request
    ) {
        OrderDtos.CreateOrderResult result = orderService.createOrder(principal, idempotencyKey, request);
        ResponseEntity.BodyBuilder builder = ResponseEntity.status(result.httpStatus());
        if (result.replayed()) {
            builder.header("Idempotency-Replayed", "true");
        }
        return builder.body(result.response());
    }

    @GetMapping("/{id}")
    @Operation(summary = "Get order details including id, status, and total")
    public ResponseEntity<OrderDtos.OrderResponse> getOrder(
            @PathVariable("id") String orderId,
            @AuthenticationPrincipal JwtPrincipal principal
    ) {
        return ResponseEntity.ok(orderService.getOrder(orderId, principal));
    }

    @PostMapping("/{id}/status")
    @Operation(summary = "Transition order status according to the order state machine")
    public ResponseEntity<OrderDtos.OrderResponse> updateStatus(
            @PathVariable("id") String orderId,
            @Valid @RequestBody OrderDtos.UpdateStatusRequest request,
            @AuthenticationPrincipal JwtPrincipal principal
    ) {
        return ResponseEntity.ok(orderService.updateStatus(orderId, request.status(), principal));
    }
}
