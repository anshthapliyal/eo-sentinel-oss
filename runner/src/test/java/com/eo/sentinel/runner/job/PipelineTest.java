package com.eo.sentinel.runner.job;

import static org.assertj.core.api.Assertions.assertThat;

import com.eo.sentinel.runner.Fixtures;
import com.eo.sentinel.runner.TestRepo;
import com.eo.sentinel.runner.TestServer;
import com.eo.sentinel.runner.TestServer.Reply;
import com.eo.sentinel.runner.TestServer.Request;
import com.eo.sentinel.runner.client.BackendClient;
import com.eo.sentinel.runner.client.BackendClient.Assignment;
import com.eo.sentinel.runner.client.LokiClient;
import com.eo.sentinel.runner.client.LokiClient.LogLine;
import com.eo.sentinel.runner.config.RunnerProperties;
import com.eo.sentinel.runner.config.RunnerProperties.Repo;
import com.eo.sentinel.runner.source.SourceResolver;
import com.eo.sentinel.runner.workspace.WorkspaceBuilder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** The collect pipeline end to end against a fake Loki, a fake backend and a real throwaway git repo. */
class PipelineTest {

    static final String FINGERPRINT = "a".repeat(64);

    private final JsonMapper mapper = JsonMapper.builder().build();

    @TempDir
    Path tmp;

    private String schema() throws Exception {
        try (var in = getClass().getResourceAsStream("/investigation-result-v1.json")) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private static String lokiResponse(List<LogLine> lines) {
        StringBuilder values = new StringBuilder();
        for (LogLine l : lines) {
            if (values.length() > 0) {
                values.append(',');
            }
            values.append("[\"").append(l.tsNanos()).append("\",")
                    .append(JsonMapper.builder().build().writeValueAsString(l.text())).append("]");
        }
        return "{\"status\":\"success\",\"data\":{\"result\":[{\"stream\":{\"container_name\":\"/demo-shop-backend\"},"
                + "\"values\":[" + values + "]}]}}";
    }

    private RunnerProperties props(Path repo) {
        return new RunnerProperties(new RunnerProperties.Backend("http://unused", "k", 5),
                new RunnerProperties.Grafana("http://unused", "t", "uid", 5, 5000, 200_000, 50_000_000L, 24),
                new RunnerProperties.Source("com.example.shop", "", Map.of("backend", new Repo(repo.toString(), "main")), 40,
                        400_000, 65_536),
                new RunnerProperties.Paths(tmp.toString(), tmp.resolve("workspaces").toString()),
                new RunnerProperties.Claude("claude", 15, 15, List.of()),
                new RunnerProperties.Daemon(30, 120, 45, true, 30, 4),
                new RunnerProperties.Daily(4, 60, 5, 10));
    }

    private Assignment assignment() {
        return new Assignment(UUID.randomUUID(), "UAT", "{container_name=\"/demo-shop-backend\"}",
                "MANUAL", Fixtures.BASE.minusSeconds(3600).toString(), Fixtures.BASE.plusSeconds(3600).toString(),
                "CLAIMED", 1);
    }

    private JobProcessor processor(TestServer grafana, TestServer backendServer, Path repo) {
        RunnerProperties p = props(repo);
        BackendClient backend = new BackendClient(backendServer.url(), "k", Duration.ofSeconds(5), mapper, new long[] {1, 1});
        LokiClient loki = new LokiClient(grafana.url(), "uid", "t", Duration.ofSeconds(5), mapper, 5000, 200_000,
                50_000_000L, 24);
        return new JobProcessor(backend, loki, new SourceResolver(p.source().repositories(), "", mapper),
                new WorkspaceBuilder(p.paths().workspacesDir(), mapper), p, mapper);
    }

    private final java.util.concurrent.atomic.AtomicBoolean submitted = new java.util.concurrent.atomic.AtomicBoolean();

    private Reply backendReply(Request r) {
        String path = r.pathAndQuery();
        if (path.endsWith("/heartbeat") && submitted.get()) {
            // Like the real backend: a job that is READY_FOR_REVIEW no longer accepts progress heartbeats.
            return new Reply(409, "{\"code\":\"INVALID_STATE\",\"detail\":\"The job is READY_FOR_REVIEW\"}");
        }
        if (path.endsWith("/occurrences")) {
            submitted.set(true);
            return Reply.ok("{\"jobStatus\":\"READY_FOR_REVIEW\",\"activeIncidents\":1,\"incidents\":["
                    + "{\"incidentId\":\"" + UUID.randomUUID() + "\",\"fingerprint\":\"" + FINGERPRINT
                    + "\",\"status\":\"OPEN\",\"severity\":\"HIGH\",\"isNew\":true}]}");
        }
        if (path.contains("/schema/")) {
            try {
                return Reply.ok(schema());
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }
        return Reply.ok("{}");
    }

    @Test
    void collectsParsesRedactsSubmitsAndBuildsAWorkspace() throws Exception {
        Path repo = tmp.resolve("backend");
        TestRepo.create(repo);
        String[] lines = Fixtures.concat(Fixtures.npeRequest("t1", 7), Fixtures.npeRequest("t2", 8),
                new String[] {Fixtures.header("ERROR", "com.example.shop.X", "t3", "mail ravi@example.com failed")});
        try (TestServer grafana = new TestServer(r -> Reply.ok(lokiResponse(Fixtures.lines(lines))));
                TestServer backendServer = new TestServer(this::backendReply)) {
            Assignment job = assignment();

            JobProcessor.Outcome outcome = processor(grafana, backendServer, repo).process(job);

            assertThat(outcome.success()).isTrue();
            assertThat(outcome.jobStatus()).isEqualTo("READY_FOR_REVIEW");
            assertThat(outcome.linesRead()).isEqualTo(lines.length);

            Request submitted = backendServer.requestsTo("/api/runner/jobs/" + job.id() + "/occurrences").get(0);
            assertThat(submitted.idempotencyKey()).isEqualTo("occ-" + job.id() + "-1");
            JsonNode body = mapper.readTree(submitted.body());
            assertThat(body.path("deployedShaSource").asString()).isEqualTo("LOCAL_HEAD");
            assertThat(body.path("deployedShas").path("backend").asString()).isEqualTo(TestRepo.head(repo));
            assertThat(body.path("redactionCounts").path("EMAIL").asInt()).isGreaterThan(0);
            assertThat(body.path("groups")).hasSize(2);
            JsonNode npe = body.path("groups").get(0);
            assertThat(npe.path("count").asInt()).isEqualTo(2);
            assertThat(npe.path("exceptionType").asString()).isEqualTo("java.lang.NullPointerException");
            assertThat(npe.path("appFrame").asString()).isEqualTo("OrderService.placeOrder");
            assertThat(npe.path("endpoint").asString()).isEqualTo("OrderController.placeOrder");
            assertThat(submitted.body()).doesNotContain("ravi@example.com").doesNotContain("userId");

            Path ws = tmp.resolve("workspaces").resolve(job.id().toString());
            assertThat(ws.resolve("CLAUDE.md")).exists();
            assertThat(ws.resolve("schema.json")).exists();
            assertThat(ws.resolve("evidence/L1.txt")).exists();
            assertThat(ws.resolve("source/index.json")).exists();
            JsonNode incidents = mapper.readTree(Files.readString(ws.resolve("incidents.json")));
            assertThat(incidents.path("incidents").get(0).path("fingerprint").asString()).isEqualTo(FINGERPRINT);
            assertThat(incidents.path("incidents").get(0).path("analyse").asBoolean()).isTrue();
            assertThat(Files.readString(ws.resolve("evidence/L1.txt"))).contains("NullPointerException")
                    .doesNotContain("userId");
            assertThat(Files.readString(ws.resolve("source/index.json"))).contains("OrderService.java")
                    .contains(TestRepo.head(repo));
            assertThat(backendServer.requestsTo("/api/runner/jobs/" + job.id() + "/heartbeat")).isNotEmpty();
        }
    }

    @Test
    void anEmptyWindowSubmitsNothingToReviewAndBuildsNoWorkspace() throws Exception {
        Path repo = tmp.resolve("backend");
        TestRepo.create(repo);
        try (TestServer grafana = new TestServer(r -> Reply.ok(lokiResponse(Fixtures.lines(
                Fixtures.header("INFO", "com.example.shop.X", "t1", "all good")))));
                TestServer backendServer = new TestServer(r -> r.pathAndQuery().endsWith("/occurrences")
                        ? Reply.ok("{\"jobStatus\":\"COMPLETED\",\"activeIncidents\":0,\"incidents\":[]}")
                        : Reply.ok("{}"))) {
            Assignment job = assignment();

            JobProcessor.Outcome outcome = processor(grafana, backendServer, repo).process(job);

            assertThat(outcome.success()).isTrue();
            assertThat(outcome.jobStatus()).isEqualTo("COMPLETED");
            assertThat(tmp.resolve("workspaces").resolve(job.id().toString())).doesNotExist();
        }
    }

    @Test
    void grafanaProblemsFailTheJobWithAUsefulCode() throws Exception {
        Path repo = tmp.resolve("backend");
        TestRepo.create(repo);
        try (TestServer grafana = new TestServer(r -> Reply.status(401));
                TestServer backendServer = new TestServer(this::backendReply)) {
            Assignment job = assignment();

            JobProcessor.Outcome outcome = processor(grafana, backendServer, repo).process(job);

            assertThat(outcome.success()).isFalse();
            Request fail = backendServer.requestsTo("/api/runner/jobs/" + job.id() + "/fail").get(0);
            assertThat(fail.idempotencyKey()).startsWith("fail-");
            assertThat(fail.body()).contains("GRAFANA_UNAVAILABLE").contains("rejected the token");
            assertThat(backendServer.requestsTo("/api/runner/jobs/" + job.id() + "/occurrences")).isEmpty();
        }
    }

    @Test
    void aRejectedSubmissionIsReportedAsFailed() throws Exception {
        Path repo = tmp.resolve("backend");
        TestRepo.create(repo);
        try (TestServer grafana = new TestServer(r -> Reply.ok(lokiResponse(Fixtures.lines(Fixtures.npeRequest("t1", 7)))));
                TestServer backendServer = new TestServer(r -> r.pathAndQuery().endsWith("/occurrences")
                        ? new Reply(400, "{\"code\":\"VALIDATION_FAILED\"}") : Reply.ok("{}"))) {
            Assignment job = assignment();

            JobProcessor.Outcome outcome = processor(grafana, backendServer, repo).process(job);

            assertThat(outcome.success()).isFalse();
            assertThat(backendServer.requestsTo("/api/runner/jobs/" + job.id() + "/fail").get(0).body())
                    .contains("INVALID_PAYLOAD");
        }
    }
}
