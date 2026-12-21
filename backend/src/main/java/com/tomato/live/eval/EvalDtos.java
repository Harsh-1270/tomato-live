package com.tomato.live.eval;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.util.List;

public final class EvalDtos {

    private EvalDtos() {}

    public record EvalActorsRequest(
            @Min(0) @Max(500) int riders,
            @Min(0) @Max(200) int restaurants,
            @Min(0) @Max(500) int customers,
            @NotNull @Valid Coordinates near,
            @Min(1) @Max(10) Integer riderCapacity
    ) {}

    public record Coordinates(
            @NotNull @DecimalMin("-90.0") @DecimalMax("90.0") Double lat,
            @NotNull @DecimalMin("-180.0") @DecimalMax("180.0") Double lng
    ) {}

    public record EvalRider(String id, String token, int capacity) {}
    public record EvalActor(String id, String token) {}

    public record EvalActorsResponse(
            List<EvalRider> riders,
            List<EvalActor> restaurants,
            List<EvalActor> customers
    ) {}
}
