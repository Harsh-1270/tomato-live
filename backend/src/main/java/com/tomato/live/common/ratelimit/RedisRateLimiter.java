package com.tomato.live.common.ratelimit;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * Atomic Redis Lua token-bucket rate limiter.
 * Fails open on transient Redis errors so temporary cache blips never take down order dispatch.
 */
@Component
@ConditionalOnProperty(prefix = "app.redis", name = "enabled", havingValue = "true", matchIfMissing = true)
public class RedisRateLimiter implements RateLimiter {

    private static final Logger log = LoggerFactory.getLogger(RedisRateLimiter.class);

    private static final DefaultRedisScript<List> TOKEN_BUCKET_SCRIPT = new DefaultRedisScript<>("""
            local key = KEYS[1]
            local capacity = tonumber(ARGV[1])
            local refill_per_ms = tonumber(ARGV[2])
            local now_ms = tonumber(ARGV[3])

            local data = redis.call('HMGET', key, 'tokens', 'ts')
            local tokens = tonumber(data[1])
            local last_ts = tonumber(data[2])

            if tokens == nil or last_ts == nil then
                tokens = capacity
                last_ts = now_ms
            else
                local elapsed = math.max(0, now_ms - last_ts)
                tokens = math.min(capacity, tokens + (elapsed * refill_per_ms))
                last_ts = now_ms
            end

            local allowed = 0
            local retry_ms = 0
            if tokens >= 1 then
                tokens = tokens - 1
                allowed = 1
            else
                retry_ms = math.ceil((1 - tokens) / refill_per_ms)
            end

            redis.call('HMSET', key, 'tokens', tostring(tokens), 'ts', tostring(last_ts))
            local ttl_sec = math.max(10, math.ceil((capacity / refill_per_ms) / 1000) * 2)
            redis.call('EXPIRE', key, ttl_sec)

            return { allowed, math.floor(tokens), retry_ms }
            """, List.class);

    private final StringRedisTemplate redisTemplate;

    public RedisRateLimiter(StringRedisTemplate redisTemplate) {
        this.redisTemplate = redisTemplate;
    }

    @Override
    @SuppressWarnings("unchecked")
    public Result tryConsume(String key, double refillPerSecond, int capacity) {
        try {
            double refillPerMs = Math.max(refillPerSecond, 0.001) / 1000.0;
            long nowMs = System.currentTimeMillis();
            List<Long> res = redisTemplate.execute(
                    TOKEN_BUCKET_SCRIPT,
                    List.of("rl:" + key),
                    String.valueOf(capacity),
                    String.valueOf(refillPerMs),
                    String.valueOf(nowMs)
            );
            if (res == null || res.size() < 3) {
                return new Result(true, capacity, 0);
            }
            boolean allowed = res.get(0) == 1L;
            int remaining = Math.max(0, res.get(1).intValue());
            long retryAfterSec = allowed ? 0 : Math.max(1, (long) Math.ceil(res.get(2) / 1000.0));
            return new Result(allowed, remaining, retryAfterSec);
        } catch (Exception ex) {
            log.warn("Rate limiter Redis error for key={}, failing open: {}", key, ex.getMessage());
            return new Result(true, capacity, 0);
        }
    }
}
