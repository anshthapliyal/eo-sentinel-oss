package com.eo.sentinel.job;

import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * In-memory counters so an idle runner poll (and the periodic lease sweep) can be answered without a
 * database query. That is what lets Neon scale to zero while the runner is polling.
 * Safe because the app runs as a single instance. Counts are loaded at startup and corrected after sweeps.
 */
@Component
public class WorkSignal {

    private final JdbcClient jdbc;
    private final AtomicInteger pending = new AtomicInteger();
    private final AtomicInteger leased = new AtomicInteger();

    public WorkSignal(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void refresh() {
        pending.set(count("status = 'PENDING'"));
        leased.set(count("status in ('CLAIMED', 'COLLECTING', 'ANALYSING')"));
    }

    private int count(String where) {
        return jdbc.sql("select count(*) from investigation_jobs where " + where).query(Integer.class).single();
    }

    public boolean hasPending() {
        return pending.get() > 0;
    }

    public boolean hasLeased() {
        return leased.get() > 0;
    }

    public void pendingAdded() {
        pending.incrementAndGet();
    }

    public void pendingRemoved() {
        pending.updateAndGet(v -> Math.max(0, v - 1));
    }

    public void leasedAdded() {
        leased.incrementAndGet();
    }

    public void leasedRemoved() {
        leased.updateAndGet(v -> Math.max(0, v - 1));
    }
}
