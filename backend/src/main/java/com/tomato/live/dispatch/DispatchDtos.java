package com.tomato.live.dispatch;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import com.tomato.live.order.OrderDtos;

public final class DispatchDtos {

    private DispatchDtos() {}

    /**
     * Matches required eval contract: GET /api/riders/:id/offers
     * returns {"offers": [{"offer_id", "order_id", ...}]}
     */
    public record OfferSummary(
            String offerId,
            String orderId,
            Double distanceKm,
            Instant expiresAt,
            boolean batched,
            String batchWithOrderId,
            Double detourKm,
            OrderDtos.Coordinates pickup,
            OrderDtos.Coordinates drop,
            String restaurantId,
            BigDecimal total
    ) {}

    public record RiderOffersResponse(List<OfferSummary> offers) {}

    public record AcceptOfferResponse(
            String offerId,
            String orderId,
            String riderId,
            String status,
            int riderActiveOrders,
            int riderMaxCapacity,
            boolean batched,
            String batchWithOrderId,
            Double detourKm,
            Instant assignedAt
    ) {}

    public record RejectOfferResponse(
            String offerId,
            String orderId,
            String status
    ) {}
}
