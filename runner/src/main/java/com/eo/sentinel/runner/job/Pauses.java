package com.eo.sentinel.runner.job;

import java.time.Duration;
import java.time.Instant;

/** Waiting that follows the wall clock, so a laptop that slept through a pause carries on as soon as it wakes. */
final class Pauses {

    private static final long STEP_MILLIS = 15_000;

    private Pauses() {
    }

    /** Sleeps until {@code duration} of wall-clock time has passed (or the thread is interrupted). */
    static void sleep(Duration duration) {
        Instant until = Instant.now().plus(duration);
        while (true) {
            long left = Duration.between(Instant.now(), until).toMillis();
            if (left <= 0) {
                return;
            }
            try {
                Thread.sleep(Math.min(left, STEP_MILLIS));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }
}
