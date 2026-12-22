package com.tomato.live.common.ratelimit;

public interface RateLimiter {

    record Result(boolean allowed, int remaining, long retryAfterSeconds) {}

    Result tryConsume(String key, double refillPerSecond, int capacity);
}
