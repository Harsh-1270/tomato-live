package com.tomato.live.common;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.List;

@ConfigurationProperties(prefix = "app")
public record AppProperties(
        Jwt jwt,
        Payment payment,
        Eval eval,
        Cors cors,
        Dispatch dispatch
) {
    public record Jwt(String secret, long ttlMinutes) {}
    public record Payment(String webhookSecret, long replayToleranceSeconds) {}
    public record Eval(boolean enabled) {}
    public record Cors(List<String> allowedOrigins) {}
    public record Dispatch(double initialRadiusKm, int maxAttempts, int offerTtlSeconds) {}
}
