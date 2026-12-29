package com.freshmart.security;

import java.time.Duration;

public interface RateLimiter {
    /** @return true if the request is within the limit for this key and window. */
    boolean tryAcquire(String key, int limit, Duration window);
}
