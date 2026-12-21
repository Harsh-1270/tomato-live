package com.tomato.live.auth;

import jakarta.validation.constraints.*;

public final class AuthDtos {

    private AuthDtos() {}

    public record RegisterRequest(
            @NotBlank @Email @Size(max = 255) String email,
            @NotBlank @Size(min = 6, max = 128) String password,
            @NotBlank @Size(max = 160) String name,
            @NotNull Role role,
            @DecimalMin("-90.0") @DecimalMax("90.0") Double lat,
            @DecimalMin("-180.0") @DecimalMax("180.0") Double lng,
            @Min(1) @Max(10) Integer riderCapacity
    ) {}

    public record LoginRequest(
            @NotBlank @Email String email,
            @NotBlank String password
    ) {}

    public record AuthResponse(
            String id,
            String email,
            String name,
            Role role,
            String token,
            Integer capacity
    ) {}

    public record MeResponse(
            String id,
            String email,
            String name,
            Role role,
            Double lat,
            Double lng,
            Integer capacity,
            Integer activeOrders,
            Boolean online
    ) {}
}
