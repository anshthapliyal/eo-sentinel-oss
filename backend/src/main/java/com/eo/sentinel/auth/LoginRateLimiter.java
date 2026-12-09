package com.eo.sentinel.auth;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Component;

/** In-memory failed-login limiter per IP and per email (one instance, so no shared store needed). */
@Component
public class LoginRateLimiter {

    private static final int MAX_FAILURES = 5;
    private static final Duration WINDOW = Duration.ofMinutes(15);

    private final ConcurrentHashMap<String, Deque<Instant>> failures = new ConcurrentHashMap<>();

    public boolean isBlocked(String ip, String email) {
        return count("ip:" + ip) >= MAX_FAILURES * 4 || count("em:" + email.toLowerCase()) >= MAX_FAILURES;
    }

    public void recordFailure(String ip, String email) {
        add("ip:" + ip);
        add("em:" + email.toLowerCase());
    }

    public void recordSuccess(String email) {
        failures.remove("em:" + email.toLowerCase());
    }

    private void add(String key) {
        Deque<Instant> q = failures.computeIfAbsent(key, k -> new ArrayDeque<>());
        synchronized (q) {
            q.addLast(Instant.now());
        }
    }

    private int count(String key) {
        Deque<Instant> q = failures.get(key);
        if (q == null) {
            return 0;
        }
        synchronized (q) {
            Instant cutoff = Instant.now().minus(WINDOW);
            while (!q.isEmpty() && q.peekFirst().isBefore(cutoff)) {
                q.pollFirst();
            }
            return q.size();
        }
    }
}
