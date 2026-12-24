package com.tomato.live.order;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

public final class OrderDtos {

    private OrderDtos() {}

    public record OrderItem(
            @NotBlank @Size(max = 120) String name,
            @Min(1) @Max(50) int quantity,
            @NotNull @DecimalMin("0.01") BigDecimal price
    ) {}

    public record CreateOrderRequest(
            @NotBlank @Size(max = 64) String restaurantId,
            @Valid List<OrderItem> items,
            @DecimalMin("0.01") BigDecimal total,
            @DecimalMin("-90.0") @DecimalMax("90.0") Double dropLat,
            @DecimalMin("-180.0") @DecimalMax("180.0") Double dropLng,
            @Min(1) @Max(180) Integer prepTimeMinutes,
            @Size(max = 500) String notes
    ) {}

    public record UpdateStatusRequest(
            @NotNull OrderStatus status
    ) {}

    public record Coordinates(double lat, double lng) {}

    public record OrderResponse(
            String id,
            OrderStatus status,
            PaymentStatus paymentStatus,
            BigDecimal total,
            String customerId,
            String restaurantId,
            String assignedRiderId,
            List<OrderItem> items,
            Coordinates pickup,
            Coordinates drop,
            Coordinates riderLocation,
            int prepTimeMinutes,
            String notes,
            Integer etaSeconds,
            Instant placedAt,
            Instant acceptedAt,
            Instant readyAt,
            Instant assignedAt,
            Instant pickedUpAt,
            Instant deliveredAt,
            Instant cancelledAt,
            Instant createdAt,
            Instant updatedAt
    ) {}

    public record CreateOrderResult(
            OrderResponse response,
            int httpStatus,
            boolean replayed
    ) {}
}
