package com.eo.sentinel.runner.job;

import com.eo.sentinel.runner.client.BackendClient;
import com.eo.sentinel.runner.client.BackendClient.Assignment;
import com.eo.sentinel.runner.config.RunnerProperties;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;

/**
 * The runner daemon: say hello, then poll for work and process it. Polling is adaptive (frequent while
 * work is flowing, slow when idle) and failures back off exponentially, so a down VPN or backend never
 * turns into a tight loop. It can be stopped and restarted at any point: the job record in the backend
 * and the workspace on disk say where things stand.
 *
 * <p>With an {@link Analyser} (auto-analysis on), each job is analysed with Claude Code right after its
 * evidence is collected. At start-up the daemon also picks up jobs this machine collected earlier that are
 * still waiting for analysis. A failed analysis is retried later from memory, so idle polling still never
 * touches the database.
 */
public class Daemon {

    private static final Logger log = LoggerFactory.getLogger(Daemon.class);
    private static final Duration BUSY_WINDOW = Duration.ofMinutes(10);
    private static final long MAX_BACKOFF_SECONDS = 300;
    private static final String READY = "READY_FOR_REVIEW";
    private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    /** Job statuses that mean today's investigation needs nothing more from this machine. */
    public static final Set<String> DONE = Set.of("COMPLETED", "CANCELLED");

    private record Retry(int attempts, Instant notBefore) {
    }

    private final BackendClient backend;
    private final JobProcessor processor;
    private final Analyser analyser;
    private final RunnerProperties.Daemon cfg;
    private final String version;
    private final String hostname;
    private final Supplier<Instant> clock;
    private final BackendWaker waker;
    private final Consumer<Duration> pause;
    private final Map<UUID, Retry> retries = new LinkedHashMap<>();
    private boolean backlogChecked;

    /** {@code analyser} may be null: jobs are then only collected and wait for {@code analyze}. */
    public Daemon(BackendClient backend, JobProcessor processor, Analyser analyser, RunnerProperties.Daemon cfg,
            String version, String hostname) {
        this(backend, processor, analyser, cfg, version, hostname, (BackendWaker) null);
    }

    /** {@code waker} (may be null) wakes the sleeping backend before each daily attempt. */
    public Daemon(BackendClient backend, JobProcessor processor, Analyser analyser, RunnerProperties.Daemon cfg,
            String version, String hostname, BackendWaker waker) {
        this(backend, processor, analyser, cfg, version, hostname, Instant::now, waker, Pauses::sleep);
    }

    Daemon(BackendClient backend, JobProcessor processor, Analyser analyser, RunnerProperties.Daemon cfg,
            String version, String hostname, Supplier<Instant> clock) {
        this(backend, processor, analyser, cfg, version, hostname, clock, null, Pauses::sleep);
    }

    Daemon(BackendClient backend, JobProcessor processor, Analyser analyser, RunnerProperties.Daemon cfg,
            String version, String hostname, Supplier<Instant> clock, BackendWaker waker, Consumer<Duration> pause) {
        this.backend = backend;
        this.processor = processor;
        this.analyser = analyser;
        this.cfg = cfg;
        this.version = version;
        this.hostname = hostname;
        this.clock = clock;
        this.waker = waker;
        this.pause = pause;
    }

    /** Polls once: claims and processes a job if there is one. */
    public Optional<JobProcessor.Outcome> pollOnce() {
        Optional<Assignment> next = backend.nextJob();
        if (next.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(processor.process(next.get()));
    }

    /** Runs until {@code stop} says so. {@code out} receives one human-readable line per event. */
    public void run(BooleanSupplier stop, Consumer<String> out, boolean once) {
        long backoff = 0;
        Instant lastWork = Instant.EPOCH;
        boolean greeted = false;
        while (!stop.getAsBoolean()) {
            try {
                if (!greeted) {
                    backend.hello(version, hostname);
                    greeted = true;
                    out.accept("Connected to the backend; polling for work" + (analyser == null ? ""
                            : " (jobs are analysed with Claude Code as soon as they are collected)"));
                }
                Optional<JobProcessor.Outcome> outcome = pollOnce();
                backoff = 0;
                if (outcome.isPresent()) {
                    JobProcessor.Outcome o = outcome.get();
                    out.accept("Job " + o.jobId() + ": " + (o.success() ? o.jobStatus() + " - " + o.message()
                            : "FAILED - " + o.message()));
                    if (analyser != null && o.success() && READY.equals(o.jobStatus())) {
                        analyse(o.jobId(), out);
                    }
                    lastWork = Instant.now();
                    if (once) {
                        return;
                    }
                    continue;
                }
                if (analyser != null && analyseWaiting(out)) {
                    lastWork = Instant.now();
                    if (once) {
                        return;
                    }
                    continue;
                }
                if (once) {
                    out.accept("No pending jobs");
                    return;
                }
                boolean busy = Instant.now().isBefore(lastWork.plus(BUSY_WINDOW));
                sleep(busy ? cfg.pollSeconds() : cfg.idlePollSeconds(), stop);
            } catch (RuntimeException e) {
                backoff = backoff == 0 ? 15 : Math.min(backoff * 2, MAX_BACKOFF_SECONDS);
                log.warn("Poll failed: {}. Retrying in {}s", e.getMessage(), backoff);
                out.accept("Backend problem: " + e.getMessage() + " (retrying in " + backoff + "s)");
                if (once) {
                    throw e;
                }
                sleep(backoff, stop);
            }
        }
    }

    /**
     * The daily run with its own retries: up to {@code attempts} passes of {@link #daily(String, Consumer)},
     * {@code retryPause} apart, stopping as soon as today's job is finished. A pass that cannot reach the backend
     * or Grafana (VPN down), or leaves the job unfinished, is tried again; a 4xx answer (for example a rejected
     * runner key) is not, since waiting does not fix it. Returns today's job status after the last pass, or
     * rethrows the last pass's error.
     */
    public String daily(String environment, int attempts, Duration retryPause, Consumer<String> out) {
        RuntimeException error = null;
        String status = null;
        for (int attempt = 1; attempt <= attempts; attempt++) {
            out.accept("Attempt " + attempt + " of " + attempts + " at "
                    + STAMP.format(clock.get().atZone(ZoneId.systemDefault())));
            try {
                status = daily(environment, out);
                error = null;
                if (DONE.contains(status)) {
                    return status;
                }
            } catch (BackendClient.BackendException e) {
                if (e.status() < 500) {
                    throw e;
                }
                error = e;
            } catch (RuntimeException e) {
                error = e;
            }
            if (error != null) {
                log.warn("Daily attempt {} failed: {}", attempt, error.getMessage());
                out.accept("Attempt " + attempt + " failed: " + error.getMessage());
            }
            if (attempt < attempts) {
                out.accept("Not finished; trying again in " + retryPause.toMinutes() + " min");
                pause.accept(retryPause);
            } else {
                out.accept("Not finished after " + attempts + " attempts; tomorrow's run carries on from here");
            }
        }
        if (error != null) {
            throw error;
        }
        return status;
    }

    /**
     * One pass for the daily schedule: wake the backend, start (or find) today's investigation, collect every
     * pending job oldest first (so a day the laptop missed is done before today), analyse each with Claude Code,
     * pick up jobs collected here earlier but not yet analysed, then return today's job status. A failed
     * collection ends the pass: the job goes back to the queue and the next pass retries it. Needs an analyser.
     */
    public String daily(String environment, Consumer<String> out) {
        backlogChecked = false;
        if (waker != null) {
            waker.wake(out);
        }
        backend.hello(version, hostname);
        JsonNode answer = backend.dailyJob(environment);
        JsonNode job = answer.get("job");
        UUID id = UUID.fromString(job.get("id").asString());
        out.accept((answer.get("created").asBoolean() ? "Started" : "Continuing") + " today's " + environment
                + " investigation " + id + " (" + job.get("windowStart").asString() + " to "
                + job.get("windowEnd").asString() + ", " + job.get("status").asString() + ")");
        while (true) {
            Optional<JobProcessor.Outcome> outcome = pollOnce();
            if (outcome.isEmpty()) {
                break;
            }
            JobProcessor.Outcome o = outcome.get();
            out.accept("Job " + o.jobId() + ": " + (o.success() ? o.jobStatus() + " - " + o.message()
                    : "FAILED - " + o.message()));
            if (!o.success()) {
                out.accept("Collection failed, so stopping this attempt here");
                break;
            }
            if (READY.equals(o.jobStatus())) {
                analyse(o.jobId(), out);
            }
        }
        analyseWaiting(out);
        String status = backend.job(id).get("status").asString();
        out.accept("Today's investigation " + id + " is " + status);
        return status;
    }

    /**
     * Analyses what is waiting: at start-up, the jobs in READY_FOR_REVIEW whose workspace is on this machine;
     * afterwards, only failed analyses whose retry time has come (tracked in memory, no database call).
     * Returns true when it analysed anything.
     */
    private boolean analyseWaiting(Consumer<String> out) {
        List<UUID> due = new ArrayList<>();
        if (!backlogChecked) {
            for (Assignment a : backend.jobsByStatus(READY)) {
                if (analyser.hasWorkspace(a.id()) && !retries.containsKey(a.id())) {
                    due.add(a.id());
                }
            }
            backlogChecked = true;
        }
        Instant now = clock.get();
        retries.forEach((id, r) -> {
            if (!r.notBefore().isAfter(now) && !due.contains(id)) {
                due.add(id);
            }
        });
        for (UUID id : due) {
            analyse(id, out);
        }
        return !due.isEmpty();
    }

    private void analyse(UUID jobId, Consumer<String> out) {
        out.accept("Job " + jobId + ": analysing with Claude Code");
        AnalysisService.Outcome o;
        try {
            o = analyser.analyze(jobId);
        } catch (RuntimeException e) {
            o = new AnalysisService.Outcome(jobId, false, e.getClass().getSimpleName() + ": " + e.getMessage());
        }
        if (o.success()) {
            retries.remove(jobId);
            out.accept("Job " + jobId + ": COMPLETED - " + o.message());
            return;
        }
        Retry previous = retries.get(jobId);
        int attempts = previous == null ? 1 : previous.attempts() + 1;
        if (attempts >= cfg.analysisMaxAttempts()) {
            retries.remove(jobId);
            out.accept("Job " + jobId + ": analysis not done - " + o.message() + " (gave up after " + attempts
                    + " attempts; fix the cause, then run `analyze " + jobId + "` or restart the daemon)");
        } else {
            retries.put(jobId, new Retry(attempts, clock.get().plus(Duration.ofMinutes(cfg.analysisRetryMinutes()))));
            out.accept("Job " + jobId + ": analysis not done - " + o.message() + " (retrying in "
                    + cfg.analysisRetryMinutes() + " min)");
        }
    }

    private static void sleep(long seconds, BooleanSupplier stop) {
        long until = System.nanoTime() + Duration.ofSeconds(seconds).toNanos();
        while (System.nanoTime() < until && !stop.getAsBoolean()) {
            try {
                Thread.sleep(500);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }
}
