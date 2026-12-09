package com.eo.sentinel.runner.job;

import com.eo.sentinel.runner.client.BackendClient;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Renews a job's lease in the background while long work (reading Loki, running Claude) is in progress. */
public class HeartbeatKeeper implements AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(HeartbeatKeeper.class);

    private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "heartbeat");
        t.setDaemon(true);
        return t;
    });

    public HeartbeatKeeper(BackendClient backend, UUID jobId, int intervalSeconds) {
        scheduler.scheduleWithFixedDelay(() -> {
            try {
                backend.heartbeat(jobId, null, null);
            } catch (RuntimeException e) {
                log.warn("Heartbeat for job {} failed: {}", jobId, e.getMessage());
            }
        }, intervalSeconds, intervalSeconds, TimeUnit.SECONDS);
    }

    @Override
    public void close() {
        scheduler.shutdownNow();
    }
}
