package com.eo.sentinel.runner.job;

import com.eo.sentinel.runner.client.BackendHealthClient;
import com.eo.sentinel.runner.client.BackendHealthClient.HealthResult;
import java.time.Duration;
import java.time.Instant;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Wakes the hosted backend before the daily run talks to it. On the free hosting tier the service sleeps when
 * idle and takes a minute or more to start, longer than a normal call waits. The public health endpoint is
 * polled until it says UP, for at most {@code maxWait}; normal call timeouts stay short.
 */
public class BackendWaker {

    private final BackendHealthClient health;
    private final Duration maxWait;
    private final Duration interval;
    private final Supplier<Instant> clock;
    private final Consumer<Duration> pause;

    public BackendWaker(BackendHealthClient health, Duration maxWait, Duration interval) {
        this(health, maxWait, interval, Instant::now, Pauses::sleep);
    }

    BackendWaker(BackendHealthClient health, Duration maxWait, Duration interval, Supplier<Instant> clock,
            Consumer<Duration> pause) {
        this.health = health;
        this.maxWait = maxWait;
        this.interval = interval;
        this.clock = clock;
        this.pause = pause;
    }

    /** Returns once the backend is up; throws when it is still not up after {@code maxWait}. */
    public void wake(Consumer<String> out) {
        Instant started = clock.get();
        Instant deadline = started.plus(maxWait);
        out.accept("Waking the backend (it sleeps when idle; waiting up to " + describe(maxWait) + ")...");
        while (true) {
            HealthResult r = health.check();
            if (r.up()) {
                out.accept("Backend is up (after " + Duration.between(started, clock.get()).toSeconds() + " s)");
                return;
            }
            if (!clock.get().isBefore(deadline)) {
                throw new IllegalStateException("Cannot reach the backend: still not up after " + describe(maxWait)
                        + " (last check: " + r.detail() + ")");
            }
            pause.accept(interval);
        }
    }

    private static String describe(Duration d) {
        return d.toSeconds() % 60 == 0 && d.toMinutes() > 0 ? d.toMinutes() + " min" : d.toMillis() + " ms";
    }
}
