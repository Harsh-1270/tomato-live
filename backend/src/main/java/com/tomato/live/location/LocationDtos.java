package com.tomato.live.location;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotNull;

import java.time.Instant;
import java.util.Set;

public final class LocationDtos {

    private LocationDtos() {}

    public record PingRequest(
            @NotNull @DecimalMin("-90.0") @DecimalMax("90.0") Double lat,
            @NotNull @DecimalMin("-180.0") @DecimalMax("180.0") Double lng,
            @DecimalMin("0.0") @DecimalMax("360.0") Double heading,
            @DecimalMin("0.0") @DecimalMax("60.0") Double speedMps,
            Long timestamp
    ) {}

    public record PingResponse(
            String riderId,
            double lat,
            double lng,
            boolean online,
            Instant recordedAt,
            Set<String> activeOrders
    ) {}
}
