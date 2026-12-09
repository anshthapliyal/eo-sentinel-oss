package com.eo.sentinel.runner.job;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.eo.sentinel.runner.TestServer;
import com.eo.sentinel.runner.TestServer.Reply;
import com.eo.sentinel.runner.client.BackendClient;
import com.eo.sentinel.runner.client.BackendHealthClient;
import com.eo.sentinel.runner.config.RunnerProperties;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class DaemonTest {

    private final JsonMapper mapper = JsonMapper.builder().build();
    private final RunnerProperties.Daemon cfg = new RunnerProperties.Daemon(1, 1, 45, true, 30, 3);

    private Daemon daemon(TestServer server, JobProcessor processor) {
        return daemon(server, processor, null, Instant::now);
    }

    private Daemon daemon(TestServer server, JobProcessor processor, Analyser analyser, Supplier<Instant> clock) {
        BackendClient backend = new BackendClient(server.url(), "k", Duration.ofSeconds(5), mapper, new long[] {1});
        return new Daemon(backend, processor, analyser, cfg, "test", "host", clock);
    }

    /** Fake analyser: workspaces for the given jobs, and a queue of outcomes (true = success). */
    private static final class FakeAnalyser implements Analyser {
        final Set<UUID> workspaces = new HashSet<>();
        final List<Boolean> results = new ArrayList<>();
        final List<UUID> analysed = new ArrayList<>();

        @Override
        public boolean hasWorkspace(UUID jobId) {
            return workspaces.contains(jobId);
        }

        @Override
        public AnalysisService.Outcome analyze(UUID jobId) {
            analysed.add(jobId);
            boolean ok = results.isEmpty() || results.remove(0);
            return new AnalysisService.Outcome(jobId, ok, ok ? "Stored 2 findings" : "CLAUDE_FAILED: signed out");
        }
    }

    /** A processor that does not touch Loki: it reports the job as collected and ready for review. */
    private static JobProcessor collected() {
        return new JobProcessor(null, null, null, null, null, null) {
            @Override
            public Outcome process(BackendClient.Assignment job) {
                return new Outcome(job.id(), true, "READY_FOR_REVIEW", 2, 100, "2 incidents ready for analysis");
            }
        };
    }

    private static Reply idleBackend(TestServer.Request r, String readyJobs) {
        String p = r.pathAndQuery();
        if (p.contains("/hello")) {
            return Reply.ok("{\"runnerId\":\"x\",\"workAvailable\":false}");
        }
        if (p.contains("/jobs?status=READY_FOR_REVIEW")) {
            return Reply.ok(readyJobs);
        }
        return Reply.status(204);
    }

    @Test
    void aCollectedJobIsAnalysedStraightAway() throws Exception {
        UUID id = UUID.randomUUID();
        FakeAnalyser analyser = new FakeAnalyser();
        try (TestServer server = new TestServer(r -> r.pathAndQuery().contains("/hello")
                ? Reply.ok("{\"runnerId\":\"x\",\"workAvailable\":true}")
                : r.pathAndQuery().endsWith("/jobs/next") ? Reply.ok(assignmentJson(id)) : Reply.status(204))) {
            List<String> lines = new ArrayList<>();

            daemon(server, collected(), analyser, Instant::now).run(() -> false, lines::add, true);

            assertThat(analyser.analysed).containsExactly(id);
            assertThat(lines).anyMatch(l -> l.contains("READY_FOR_REVIEW - 2 incidents"))
                    .anyMatch(l -> l.equals("Job " + id + ": COMPLETED - Stored 2 findings"));
        }
    }

    @Test
    void atStartUpJobsWaitingWithAWorkspaceHereAreAnalysedAndOthersLeftAlone() throws Exception {
        UUID mine = UUID.randomUUID();
        UUID elsewhere = UUID.randomUUID();
        FakeAnalyser analyser = new FakeAnalyser();
        analyser.workspaces.add(mine);
        String ready = "[" + assignmentJson(mine) + "," + assignmentJson(elsewhere) + "]";
        try (TestServer server = new TestServer(r -> idleBackend(r, ready))) {
            List<String> lines = new ArrayList<>();

            daemon(server, null, analyser, Instant::now).run(() -> false, lines::add, true);

            assertThat(analyser.analysed).containsExactly(mine);
            assertThat(lines).doesNotContain("No pending jobs");
        }
    }

    @Test
    void aFailedAnalysisIsRetriedLaterFromMemoryThenGivenUp() throws Exception {
        UUID id = UUID.randomUUID();
        FakeAnalyser analyser = new FakeAnalyser();
        analyser.workspaces.add(id);
        analyser.results.addAll(List.of(false, false, false));
        AtomicReference<Instant> now = new AtomicReference<>(Instant.parse("2026-11-30T10:00:00Z"));
        try (TestServer server = new TestServer(r -> idleBackend(r, "[" + assignmentJson(id) + "]"))) {
            List<String> lines = new ArrayList<>();
            Daemon d = daemon(server, null, analyser, now::get);

            d.run(() -> false, lines::add, true);              // start-up backlog: attempt 1 fails
            d.run(() -> false, lines::add, true);              // too early to retry
            now.set(now.get().plusSeconds(31 * 60));
            d.run(() -> false, lines::add, true);              // attempt 2 fails
            now.set(now.get().plusSeconds(31 * 60));
            d.run(() -> false, lines::add, true);              // attempt 3 fails: gives up
            now.set(now.get().plusSeconds(31 * 60));
            d.run(() -> false, lines::add, true);              // nothing left

            assertThat(analyser.analysed).hasSize(3);
            assertThat(lines).anyMatch(l -> l.contains("retrying in 30 min"))
                    .anyMatch(l -> l.contains("gave up after 3 attempts"));
            assertThat(lines.get(lines.size() - 1)).isEqualTo("No pending jobs");
            // The backlog is listed once, at start-up; retries come from memory.
            assertThat(server.requestsTo("/api/runner/jobs?status=READY_FOR_REVIEW")).hasSize(1);
        }
    }

    /** Backend for the daily run: today's job is handed out once by /jobs/next and ends in {@code finalStatus}. */
    private static TestServer dailyBackend(UUID id, boolean created, String finalStatus) throws Exception {
        AtomicBoolean queued = new AtomicBoolean(true);
        return new TestServer(dailyHandler(id, created, queued, () -> finalStatus));
    }

    /**
     * The daily endpoints: today's job is handed out by /jobs/next while {@code queued} is set (once, unless the
     * test puts it back), and /jobs/{id} answers {@code status}.
     */
    private static Function<TestServer.Request, Reply> dailyHandler(UUID id, boolean created, AtomicBoolean queued,
            Supplier<String> status) {
        return r -> {
            String p = r.pathAndQuery();
            if (p.contains("/hello")) {
                return Reply.ok("{\"runnerId\":\"x\",\"workAvailable\":true}");
            }
            if (p.endsWith("/jobs/daily")) {
                return Reply.ok("{\"created\":" + created + ",\"job\":{\"id\":\"" + id + "\",\"type\":\"DAILY\","
                        + "\"windowStart\":\"2026-11-29T04:30:00Z\",\"windowEnd\":\"2026-11-30T04:30:00Z\","
                        + "\"status\":\"PENDING\"}}");
            }
            if (p.endsWith("/jobs/next")) {
                return queued.getAndSet(false) ? Reply.ok(assignmentJson(id)) : Reply.status(204);
            }
            if (p.contains("/jobs?status=READY_FOR_REVIEW")) {
                return Reply.ok("[]");
            }
            if (p.endsWith("/jobs/" + id)) {
                return Reply.ok("{\"id\":\"" + id + "\",\"status\":\"" + status.get() + "\"}");
            }
            return Reply.status(404);
        };
    }

    /** A daemon for the daily run whose pauses between attempts are recorded instead of slept. */
    private Daemon dailyDaemon(TestServer server, JobProcessor processor, Analyser analyser, BackendWaker waker,
            List<Duration> pauses) {
        BackendClient backend = new BackendClient(server.url(), "k", Duration.ofSeconds(5), mapper, new long[] {1});
        return new Daemon(backend, processor, analyser, cfg, "test", "host", Instant::now, waker, pauses::add);
    }

    private static BackendWaker waker(TestServer server, Duration maxWait) {
        return new BackendWaker(new BackendHealthClient(server.url(), Duration.ofSeconds(2)), maxWait,
                Duration.ofMillis(10));
    }

    @Test
    void dailyWakesTheSleepingBackendBeforeSayingHello() throws Exception {
        UUID id = UUID.randomUUID();
        FakeAnalyser analyser = new FakeAnalyser();
        AtomicInteger healthChecks = new AtomicInteger();
        var api = dailyHandler(id, true, new AtomicBoolean(true), () -> "COMPLETED");
        try (TestServer server = new TestServer(r -> !r.pathAndQuery().equals("/actuator/health") ? api.apply(r)
                : healthChecks.incrementAndGet() < 3 ? new Reply(503, "{\"status\":\"DOWN\"}")
                : Reply.ok("{\"status\":\"UP\"}"))) {
            List<String> lines = new ArrayList<>();

            String status = dailyDaemon(server, collected(), analyser, waker(server, Duration.ofMinutes(5)),
                    new ArrayList<>()).daily("UAT", lines::add);

            assertThat(status).isEqualTo("COMPLETED");
            assertThat(lines.get(0)).startsWith("Waking the backend");
            assertThat(lines.get(1)).startsWith("Backend is up");
            assertThat(lines.get(2)).startsWith("Started today's UAT investigation " + id);
            List<String> paths = server.requests().stream().map(TestServer.Request::pathAndQuery).toList();
            assertThat(paths.subList(0, 4)).containsExactly("/actuator/health", "/actuator/health",
                    "/actuator/health", "/api/runner/hello");
        }
    }

    @Test
    void dailyStopsWaitingWhenTheBackendDoesNotWakeInTime() throws Exception {
        try (TestServer server = new TestServer(r -> new Reply(503, "{\"status\":\"DOWN\"}"))) {
            List<String> lines = new ArrayList<>();
            Daemon d = dailyDaemon(server, collected(), new FakeAnalyser(), waker(server, Duration.ofMillis(100)),
                    new ArrayList<>());

            assertThatThrownBy(() -> d.daily("UAT", lines::add)).isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("Cannot reach the backend: still not up after 100 ms")
                    .hasMessageContaining("HTTP 503");
            assertThat(server.requestsTo("/actuator/health").size()).isGreaterThan(1);
            assertThat(server.requestsTo("/api/runner/hello")).isEmpty();
        }
    }

    @Test
    void anUnfinishedDailyAttemptIsTriedAgainAnHourLaterUntilTodaysJobIsDone() throws Exception {
        UUID id = UUID.randomUUID();
        FakeAnalyser analyser = new FakeAnalyser();
        AtomicBoolean queued = new AtomicBoolean(true);
        AtomicInteger collections = new AtomicInteger();
        // First collection: the VPN is down, the job goes back to the queue. Second: collected.
        JobProcessor vpnDownOnce = new JobProcessor(null, null, null, null, null, null) {
            @Override
            public Outcome process(BackendClient.Assignment job) {
                if (collections.getAndIncrement() == 0) {
                    queued.set(true);
                    return new Outcome(job.id(), false, "FAILED", 0, 0,
                            "GRAFANA_UNAVAILABLE: Cannot reach Grafana (is the VPN up?)");
                }
                return new Outcome(job.id(), true, "READY_FOR_REVIEW", 2, 100, "2 incidents ready for analysis");
            }
        };
        try (TestServer server = new TestServer(dailyHandler(id, true, queued,
                () -> analyser.analysed.isEmpty() ? "PENDING" : "COMPLETED"))) {
            List<String> lines = new ArrayList<>();
            List<Duration> pauses = new ArrayList<>();

            String status = dailyDaemon(server, vpnDownOnce, analyser, null, pauses)
                    .daily("UAT", 4, Duration.ofMinutes(60), lines::add);

            assertThat(status).isEqualTo("COMPLETED");
            assertThat(pauses).containsExactly(Duration.ofMinutes(60));
            assertThat(analyser.analysed).containsExactly(id);
            assertThat(lines).anyMatch(l -> l.startsWith("Attempt 1 of 4 at "))
                    .anyMatch(l -> l.startsWith("Attempt 2 of 4 at "))
                    .contains("Today's investigation " + id + " is PENDING", "Not finished; trying again in 60 min",
                            "Today's investigation " + id + " is COMPLETED")
                    .noneMatch(l -> l.startsWith("Attempt 3"));
        }
    }

    @Test
    void anUnreachableBackendIsTriedAgainEachAttemptThenTheLastErrorSurfaces() throws Exception {
        try (TestServer server = new TestServer(r -> Reply.status(502))) {
            List<String> lines = new ArrayList<>();
            List<Duration> pauses = new ArrayList<>();
            Daemon d = dailyDaemon(server, collected(), new FakeAnalyser(), null, pauses);

            assertThatThrownBy(() -> d.daily("UAT", 3, Duration.ofMinutes(60), lines::add))
                    .hasMessageContaining("HTTP 502");
            assertThat(pauses).hasSize(2);
            assertThat(server.requestsTo("/api/runner/hello")).hasSize(9);   // 3 calls per attempt
            assertThat(lines).anyMatch(l -> l.startsWith("Attempt 3 failed: Backend answered HTTP 502"))
                    .contains("Not finished after 3 attempts; tomorrow's run carries on from here");
        }
    }

    @Test
    void aRejectedRunnerKeyIsNotRetried() throws Exception {
        try (TestServer server = new TestServer(r -> Reply.status(401))) {
            List<Duration> pauses = new ArrayList<>();
            Daemon d = dailyDaemon(server, collected(), new FakeAnalyser(), null, pauses);

            assertThatThrownBy(() -> d.daily("UAT", 4, Duration.ofMinutes(60), line -> { }))
                    .hasMessageContaining("HTTP 401");
            assertThat(pauses).isEmpty();
            assertThat(server.requestsTo("/api/runner/hello")).hasSize(1);
        }
    }

    @Test
    void dailyStartsTodaysJobThenCollectsAndAnalysesIt() throws Exception {
        UUID id = UUID.randomUUID();
        FakeAnalyser analyser = new FakeAnalyser();
        try (TestServer server = dailyBackend(id, true, "COMPLETED")) {
            List<String> lines = new ArrayList<>();

            String status = daemon(server, collected(), analyser, Instant::now).daily("UAT", lines::add);

            assertThat(status).isEqualTo("COMPLETED");
            assertThat(analyser.analysed).containsExactly(id);
            assertThat(lines.get(0)).startsWith("Started today's UAT investigation " + id);
            assertThat(lines).contains("Job " + id + ": COMPLETED - Stored 2 findings",
                    "Today's investigation " + id + " is COMPLETED");
            assertThat(server.requestsTo("/api/runner/jobs/daily").get(0).body()).contains("\"environment\":\"UAT\"");
        }
    }

    @Test
    void dailyStopsAfterAFailedCollectionSoTheNextRunRetries() throws Exception {
        UUID id = UUID.randomUUID();
        FakeAnalyser analyser = new FakeAnalyser();
        JobProcessor failing = new JobProcessor(null, null, null, null, null, null) {
            @Override
            public Outcome process(BackendClient.Assignment job) {
                return new Outcome(job.id(), false, "PENDING", 0, 0, "GRAFANA_UNREACHABLE: connect timed out");
            }
        };
        try (TestServer server = dailyBackend(id, false, "PENDING")) {
            List<String> lines = new ArrayList<>();

            String status = daemon(server, failing, analyser, Instant::now).daily("UAT", lines::add);

            assertThat(status).isEqualTo("PENDING");
            assertThat(analyser.analysed).isEmpty();
            assertThat(lines.get(0)).startsWith("Continuing today's UAT investigation");
            assertThat(lines).contains("Collection failed, so stopping this attempt here");
            assertThat(server.requestsTo("/api/runner/jobs/next")).hasSize(1);
        }
    }

    private static String assignmentJson(UUID id) {
        return "{\"id\":\"" + id + "\",\"environment\":\"UAT\",\"lokiSelector\":\"{a=\\\"b\\\"}\",\"type\":\"MANUAL\","
                + "\"windowStart\":\"2026-11-26T00:00:00Z\",\"windowEnd\":\"2026-11-26T01:00:00Z\","
                + "\"status\":\"CLAIMED\",\"attempt\":1}";
    }

    @Test
    void onceModeSaysHelloAndReportsWhenThereIsNothingToDo() throws Exception {
        try (TestServer server = new TestServer(r -> r.pathAndQuery().contains("/hello")
                ? Reply.ok("{\"runnerId\":\"x\",\"workAvailable\":false}") : Reply.status(204))) {
            List<String> lines = new ArrayList<>();

            daemon(server, null).run(() -> false, lines::add, true);

            assertThat(lines).containsExactly("Connected to the backend; polling for work", "No pending jobs");
            assertThat(server.requestsTo("/api/runner/hello").get(0).body()).contains("\"version\":\"test\"");
        }
    }

    @Test
    void stopsWhenAskedEvenWhileIdle() throws Exception {
        try (TestServer server = new TestServer(r -> r.pathAndQuery().contains("/hello")
                ? Reply.ok("{\"runnerId\":\"x\",\"workAvailable\":false}") : Reply.status(204))) {
            AtomicBoolean stop = new AtomicBoolean();
            Thread t = new Thread(() -> {
                try {
                    Thread.sleep(1500);
                } catch (InterruptedException ignored) {
                    // finish
                }
                stop.set(true);
            });
            t.start();
            long started = System.currentTimeMillis();

            daemon(server, null).run(stop::get, line -> { }, false);

            assertThat(System.currentTimeMillis() - started).isLessThan(10_000);
            assertThat(server.requestsTo("/api/runner/jobs/next")).isNotEmpty();
        }
    }

    @Test
    void aBackendOutageSurfacesInOnceMode() throws Exception {
        try (TestServer server = new TestServer(r -> Reply.status(500))) {
            assertThatThrownBy(() -> daemon(server, null).run(() -> false, line -> { }, true))
                    .hasMessageContaining("HTTP 500");
        }
    }
}
