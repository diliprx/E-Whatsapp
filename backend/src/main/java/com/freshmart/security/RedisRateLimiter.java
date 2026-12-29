package com.freshmart.security;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.time.Duration;

/** Redis fixed-window counter (INCR + EXPIRE). Redis is NOT authoritative for anything financial; on outage we degrade to a local limiter. */
@Component
public class RedisRateLimiter implements RateLimiter {
    private static final Logger log = LoggerFactory.getLogger(RedisRateLimiter.class);
    private final StringRedisTemplate redis;
    private final InMemoryRateLimiter fallback = new InMemoryRateLimiter();

    public RedisRateLimiter(StringRedisTemplate redis) { this.redis = redis; }

    @Override
    public boolean tryAcquire(String key, int limit, Duration window) {
        try {
            String k = "rl:" + key;
            Long n = redis.opsForValue().increment(k);
            if (n != null && n == 1L) redis.expire(k, window);
            return n == null || n <= limit;
        } catch (RuntimeException e) {
            log.warn("Redis rate limiter unavailable, using local fallback");
            return fallback.tryAcquire(key, limit, window);
        }
    }
}
