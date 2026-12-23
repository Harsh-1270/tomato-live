package com.tomato.live.common;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.List;

@ConfigurationProperties(prefix = "app")
public record AppProperties(
        Jwt jwt,
        Payment payment,
        Eval eval,
        Cors cors,
        Dispatch dispatch,
        Location location,
        RateLimit rateLimit,
        Ai ai,
        Admin admin
) {
    public record Jwt(String secret, long ttlMinutes) {}
    public record Payment(String webhookSecret, long replayToleranceSeconds) {}
    public record Eval(boolean enabled) {}
    public record Cors(List<String> allowedOrigins) {}
    public record Dispatch(
            double initialRadiusKm,
            int maxAttempts,
            int offerTtlSeconds,
            boolean workerEnabled,
            long pollIntervalMs,
            int batchSize,
            long leaseSeconds,
            double batchMaxPickupKm,
            double batchMaxDetourKm
    ) {}
    public record Location(
            long offlineThresholdSeconds,
            long sweepIntervalMs,
            long flushIntervalMs
    ) {}
    public record RateLimit(
            boolean enabled,
            double locationRefillPerSec,
            int locationBurst,
            double ordersRefillPerSec,
            int ordersBurst,
            double defaultRefillPerSec,
            int defaultBurst
    ) {}
    public record Ai(
            String provider,
            String geminiApiKey,
            String geminiModel,
            String openaiCompatBaseUrl,
            String openaiCompatApiKey,
            String openaiCompatModel,
            int timeoutSeconds
    ) {}
    public record Admin(
            String email,
            String password,
            String name
    ) {}
}
