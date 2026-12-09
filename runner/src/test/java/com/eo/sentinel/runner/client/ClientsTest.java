package com.eo.sentinel.runner.client;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.eo.sentinel.runner.TestServer;
import com.eo.sentinel.runner.TestServer.Reply;
import com.eo.sentinel.runner.client.BackendClient.Assignment;
import com.eo.sentinel.runner.client.BackendClient.BackendException;
import com.eo.sentinel.runner.client.LokiClient.LokiException;
import com.eo.sentinel.runner.client.LokiClient.ReadResult;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class ClientsTest {

    private final JsonMapper mapper = JsonMapper.builder().build();

    // ------------------------------------------------------------------ backend client

    private BackendClient backend(TestServer server) {
        return new BackendClient(server.url(), "eor_testkey123", Duration.ofSeconds(5), mapper, new long[] {1, 1});
    }

    @Test
    void backendClientSendsRunnerKeyAndIdempotencyKey() throws Exception {
        try (TestServer server = new TestServer(r -> Reply.ok("{\"jobStatus\":\"READY_FOR_REVIEW\",\"incidents\":[]}"))) {
            UUID id = UUID.randomUUID();

            backend(server).submitOccurrences(id, mapper.createObjectNode().put("linesRead", 1), "occ-1");

            var req = server.requestsTo("/api/runner/jobs/" + id + "/occurrences").get(0);
            assertThat(req.method()).isEqualTo("POST");
            assertThat(req.authorization()).isEqualTo("Runner eor_testkey123");
            assertThat(req.idempotencyKey()).isEqualTo("occ-1");
            assertThat(req.body()).contains("\"linesRead\":1");
        }
    }

    @Test
    void noContentMeansNoJob() throws Exception {
        try (TestServer server = new TestServer(r -> Reply.status(204))) {
            assertThat(backend(server).nextJob()).isEmpty();
        }
    }

    @Test
    void parsesAnAssignment() throws Exception {
        String json = "{\"id\":\"" + UUID.randomUUID() + "\",\"environment\":\"UAT\",\"lokiSelector\":\"{a=\\\"b\\\"}\","
                + "\"type\":\"MANUAL\",\"windowStart\":\"2026-11-26T00:00:00Z\",\"windowEnd\":\"2026-11-26T01:00:00Z\","
                + "\"status\":\"CLAIMED\",\"attempt\":1}";
        try (TestServer server = new TestServer(r -> Reply.ok(json))) {
            Optional<Assignment> a = backend(server).nextJob();

            assertThat(a).isPresent();
            assertThat(a.get().environment()).isEqualTo("UAT");
            assertThat(a.get().lokiSelector()).isEqualTo("{a=\"b\"}");
            assertThat(a.get().attempt()).isEqualTo(1);
        }
    }

    @Test
    void retriesServerErrorsThenSucceeds() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        try (TestServer server = new TestServer(r -> calls.incrementAndGet() < 3 ? Reply.status(503)
                : Reply.ok("{\"runnerId\":\"x\",\"workAvailable\":false}"))) {
            assertThat(backend(server).hello("1", "h").path("workAvailable").asBoolean()).isFalse();
            assertThat(calls.get()).isEqualTo(3);
        }
    }

    @Test
    void doesNotRetryClientErrors() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        try (TestServer server = new TestServer(r -> {
            calls.incrementAndGet();
            return new Reply(409, "{\"code\":\"NOT_JOB_OWNER\"}");
        })) {
            assertThatThrownBy(() -> backend(server).heartbeat(UUID.randomUUID(), "X", "m"))
                    .isInstanceOfSatisfying(BackendException.class, e -> {
                        assertThat(e.status()).isEqualTo(409);
                        assertThat(e.body()).contains("NOT_JOB_OWNER");
                    });
            assertThat(calls.get()).isEqualTo(1);
        }
    }

    @Test
    void reportsAnUnreachableBackend() {
        BackendClient c = new BackendClient("http://127.0.0.1:1", "k", Duration.ofMillis(300), mapper, new long[] {1});

        assertThatThrownBy(() -> c.nextJob()).hasMessageContaining("Cannot reach the backend");
    }

    // ------------------------------------------------------------------ loki client

    private static String lokiBody(String stream, List<long[]> tsAndIdx) {
        StringBuilder values = new StringBuilder();
        for (long[] v : tsAndIdx) {
            if (values.length() > 0) {
                values.append(',');
            }
            values.append("[\"").append(v[0]).append("\",\"line-").append(v[1]).append("\"]");
        }
        return "{\"status\":\"success\",\"data\":{\"result\":[{\"stream\":{\"container_name\":\"" + stream
                + "\"},\"values\":[" + values + "]}]}}";
    }

    private LokiClient loki(TestServer server, int pageSize, int maxLines) {
        return new LokiClient(server.url(), "uid1", "tok", Duration.ofSeconds(5), mapper, pageSize, maxLines,
                50_000_000L, 24);
    }

    @Test
    void lokiReadsPagesInOrderWithoutLosingOrDuplicatingBoundaryEntries() throws Exception {
        long t0 = 1_700_000_000_000_000_000L;
        // 7 entries; entries 2 and 3 share a timestamp that falls on a page boundary (page size 3).
        List<long[]> all = List.of(new long[] {t0 + 1, 1}, new long[] {t0 + 2, 2}, new long[] {t0 + 3, 3},
                new long[] {t0 + 3, 4}, new long[] {t0 + 4, 5}, new long[] {t0 + 5, 6}, new long[] {t0 + 6, 7});
        try (TestServer server = new TestServer(r -> {
            long start = Long.parseLong(param(r.pathAndQuery(), "start"));
            List<long[]> page = new ArrayList<>();
            for (long[] e : all) {
                if (e[0] >= start && page.size() < 3) {
                    page.add(e);
                }
            }
            return Reply.ok(lokiBody("/c", page));
        })) {
            ReadResult result = loki(server, 3, 1000).read("{container_name=\"/c\"}", Instant.ofEpochSecond(0, t0),
                    Instant.ofEpochSecond(0, t0 + 100));

            assertThat(result.truncated()).isFalse();
            assertThat(result.lines()).extracting(LokiClient.LogLine::text)
                    .containsExactly("line-1", "line-2", "line-3", "line-4", "line-5", "line-6", "line-7");
            var first = server.requests().get(0);
            assertThat(first.authorization()).isEqualTo("Bearer tok");
            assertThat(first.pathAndQuery()).startsWith("/api/datasources/proxy/uid/uid1/loki/api/v1/query_range")
                    .contains("direction=forward").contains("limit=3");
        }
    }

    @Test
    void lokiStopsAtTheLineLimitAndSaysSo() throws Exception {
        long t0 = 1_700_000_000_000_000_000L;
        try (TestServer server = new TestServer(r -> {
            List<long[]> page = new ArrayList<>();
            for (int i = 0; i < 5; i++) {
                page.add(new long[] {t0 + i, i});
            }
            return Reply.ok(lokiBody("/c", page));
        })) {
            ReadResult result = loki(server, 5, 3).read("{a=\"b\"}", Instant.ofEpochSecond(0, t0),
                    Instant.ofEpochSecond(0, t0 + 100));

            assertThat(result.truncated()).isTrue();
            assertThat(result.truncatedReason()).contains("max-lines");
            assertThat(result.lines()).hasSize(3);
        }
    }

    @Test
    void lokiSplitsLongWindowsIntoChunks() throws Exception {
        try (TestServer server = new TestServer(r -> Reply.ok(lokiBody("/c", List.of())))) {
            Instant start = Instant.parse("2026-11-20T00:00:00Z");

            loki(server, 100, 1000).read("{a=\"b\"}", start, start.plus(Duration.ofHours(60)));

            assertThat(server.requests()).hasSize(3);
        }
    }

    @Test
    void lokiExplainsAnExpiredTokenAndAnUnreachableGrafana() throws Exception {
        try (TestServer server = new TestServer(r -> Reply.status(401))) {
            assertThatThrownBy(() -> loki(server, 10, 10).read("{a=\"b\"}", Instant.now().minusSeconds(60), Instant.now()))
                    .isInstanceOf(LokiException.class).hasMessageContaining("rejected the token");
        }
        LokiClient dead = new LokiClient("http://127.0.0.1:1", "u", "t", Duration.ofMillis(300), mapper, 10, 10, 1000, 24);
        assertThatThrownBy(() -> dead.read("{a=\"b\"}", Instant.now().minusSeconds(60), Instant.now()))
                .isInstanceOf(LokiException.class).hasMessageContaining("VPN");
    }

    @Test
    void lokiPingNamesTheDatasource() throws Exception {
        try (TestServer server = new TestServer(r -> Reply.ok("{\"name\":\"loki\",\"type\":\"loki\"}"))) {
            assertThat(loki(server, 10, 10).ping()).isEqualTo("loki (loki)");
            assertThat(server.requests().get(0).pathAndQuery()).isEqualTo("/api/datasources/uid/uid1");
        }
    }

    private static String param(String pathAndQuery, String name) {
        for (String kv : pathAndQuery.substring(pathAndQuery.indexOf('?') + 1).split("&")) {
            if (kv.startsWith(name + "=")) {
                return kv.substring(name.length() + 1);
            }
        }
        throw new IllegalArgumentException(name);
    }
}
