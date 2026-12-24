package com.tomato.live.common.ratelimit;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.util.concurrent.ConcurrentHashMap;

/**
 * In-memory token-bucket rate limiter used only when app.redis.enabled=false
 * (unit tests or local Windows preview without Redis).
 */
@Component
@ConditionalOnProperty(prefix = "app.redis", name = "enabled", havingValue = "false")
public class InMemoryRateLimiter implements RateLimiter {

    private static final class Bucket {
        double tokens;
        long lastMs;

        Bucket(double tokens, long lastMs) {
            this.tokens = tokens;
            this.lastMs = lastMs;
        }
    }

    private final ConcurrentHashMap<String, Bucket> buckets = new ConcurrentHashMap<>();
    private final Clock clock;

    public InMemoryRateLimiter(Clock clock) {
        this.clock = clock;
    }

    @Override
    public Result tryConsume(String key, double refillPerSecond, int capacity) {
        long nowMs = clock.millis();
        double refillPerMs = Math.max(refillPerSecond, 0.001) / 1000.0;
        Bucket bucket = buckets.computeIfAbsent(key, k -> new Bucket(capacity, nowMs));
        synchronized (bucket) {
            long elapsed = Math.max(0, nowMs - bucket.lastMs);
            bucket.tokens = Math.min(capacity, bucket.tokens + elapsed * refillPerMs);
            bucket.lastMs = nowMs;
            if (bucket.tokens >= 1.0) {
                bucket.tokens -= 1.0;
                return new Result(true, (int) Math.floor(bucket.tokens), 0);
            }
            long retryMs = (long) Math.ceil((1.0 - bucket.tokens) / refillPerMs);
            return new Result(false, 0, Math.max(1, (long) Math.ceil(retryMs / 1000.0)));
        }
    }

    public void reset() {
        buckets.clear();
    }
}
