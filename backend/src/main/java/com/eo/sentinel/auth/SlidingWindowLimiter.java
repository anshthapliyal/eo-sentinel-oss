package com.eo.sentinel.auth;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.concurrent.ConcurrentHashMap;

/** In-memory "at most N per window" limiter keyed by string (one instance, so no shared store is needed). */
public class SlidingWindowLimiter {

    private final int max;
    private final Duration window;
    private final ConcurrentHashMap<String, Deque<Instant>> hits = new ConcurrentHashMap<>();

    public SlidingWindowLimiter(int max, Duration window) {
        this.max = max;
        this.window = window;
    }

    /** Records an attempt and says whether it is within the limit. */
    public boolean tryAcquire(String key) {
        Deque<Instant> q = hits.computeIfAbsent(key, k -> new ArrayDeque<>());
        synchronized (q) {
            Instant now = Instant.now();
            Instant cutoff = now.minus(window);
            while (!q.isEmpty() && q.peekFirst().isBefore(cutoff)) {
                q.pollFirst();
            }
            if (q.size() >= max) {
                return false;
            }
            q.addLast(now);
            return true;
        }
    }
}
