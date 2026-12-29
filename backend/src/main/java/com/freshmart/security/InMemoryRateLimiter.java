package com.freshmart.security;

import java.time.Duration;
import java.util.concurrent.ConcurrentHashMap;

/** Fixed-window per-process limiter; used only as fallback when Redis is unavailable. */
public class InMemoryRateLimiter implements RateLimiter {
    private record Window(long startMillis, int count) {}
    private final ConcurrentHashMap<String, Window> windows = new ConcurrentHashMap<>();

    @Override
    public boolean tryAcquire(String key, int limit, Duration window) {
        long now = System.currentTimeMillis();
        if (windows.size() > 50_000) windows.entrySet().removeIf(e -> now - e.getValue().startMillis() > window.toMillis());
        Window w = windows.compute(key, (k, old) ->
                (old == null || now - old.startMillis() >= window.toMillis()) ? new Window(now, 1) : new Window(old.startMillis(), old.count() + 1));
        return w.count() <= limit;
    }
}
