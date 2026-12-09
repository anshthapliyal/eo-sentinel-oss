package com.eo.sentinel.runner.client;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The runner's side of the EO Sentinel API (outbound HTTPS only). Network errors and 5xx answers are
 * retried a few times with a growing pause; 4xx answers are a real "no" and surface immediately.
 */
public class BackendClient {

    /** A non-success answer from the backend. {@code body} is the Problem Details JSON when present. */
    public static class BackendException extends RuntimeException {
        private final int status;
        private final String body;

        public BackendException(int status, String body) {
            super("Backend answered HTTP " + status + (body == null || body.isBlank() ? "" : ": " + body));
            this.status = status;
            this.body = body;
        }

        public int status() { return status; }
        public String body() { return body; }
    }

    public record Assignment(UUID id, String environment, String lokiSelector, String type, String windowStart,
            String windowEnd, String status, int attempt) {
    }

    private static final int ATTEMPTS = 3;

    private final HttpClient http;
    private final URI base;
    private final String apiKey;
    private final Duration timeout;
    private final JsonMapper mapper;
    private final long[] backoffMillis;

    public BackendClient(String baseUrl, String apiKey, Duration timeout, JsonMapper mapper) {
        this(baseUrl, apiKey, timeout, mapper, new long[] {1000, 3000});
    }

    public BackendClient(String baseUrl, String apiKey, Duration timeout, JsonMapper mapper, long[] backoffMillis) {
        this.http = HttpClient.newBuilder().connectTimeout(timeout).build();
        this.base = URI.create(baseUrl.replaceAll("/+$", ""));
        this.apiKey = apiKey;
        this.timeout = timeout;
        this.mapper = mapper;
        this.backoffMillis = backoffMillis;
    }

    public JsonNode hello(String version, String hostname) {
        return send("POST", "/api/runner/hello", mapper.createObjectNode().put("version", version)
                .put("hostname", hostname), null).orElseThrow();
    }

    /** Claims the next pending job, or empty when there is nothing to do. */
    public Optional<Assignment> nextJob() {
        return send("GET", "/api/runner/jobs/next", null, null).map(n -> mapper.convertValue(n, Assignment.class));
    }

    /** Today's daily investigation: {@code {"job": {...}, "created": true|false}}. */
    public JsonNode dailyJob(String environment) {
        return send("POST", "/api/runner/jobs/daily", mapper.createObjectNode().put("environment", environment), null)
                .orElseThrow();
    }

    public List<Assignment> jobsByStatus(String status) {
        JsonNode arr = send("GET", "/api/runner/jobs?status=" + status, null, null).orElseThrow();
        List<Assignment> out = new ArrayList<>();
        arr.forEach(n -> out.add(mapper.convertValue(n, Assignment.class)));
        return out;
    }

    public JsonNode job(UUID id) {
        return send("GET", "/api/runner/jobs/" + id, null, null).orElseThrow();
    }

    public void heartbeat(UUID id, String stage, String message) {
        var body = mapper.createObjectNode();
        if (stage != null) {
            body.put("stage", stage);
        }
        if (message != null) {
            body.put("message", message);
        }
        send("POST", "/api/runner/jobs/" + id + "/heartbeat", body, null);
    }

    public JsonNode submitOccurrences(UUID id, JsonNode body, String idempotencyKey) {
        return send("POST", "/api/runner/jobs/" + id + "/occurrences", body, idempotencyKey).orElseThrow();
    }

    public void startAnalysis(UUID id) {
        send("POST", "/api/runner/jobs/" + id + "/analysis/start", mapper.createObjectNode(), null);
    }

    public JsonNode complete(UUID id, JsonNode result, String idempotencyKey) {
        return send("POST", "/api/runner/jobs/" + id + "/complete", result, idempotencyKey).orElseThrow();
    }

    public void fail(UUID id, String code, String message, String idempotencyKey) {
        send("POST", "/api/runner/jobs/" + id + "/fail",
                mapper.createObjectNode().put("code", code).put("message", message), idempotencyKey);
    }

    public String resultSchema(String version) {
        return send("GET", "/api/runner/schema/investigation-result/" + version, null, null).orElseThrow().toString();
    }

    private Optional<JsonNode> send(String method, String path, Object body, String idempotencyKey) {
        RuntimeException last = null;
        for (int attempt = 0; attempt < ATTEMPTS; attempt++) {
            try {
                return once(method, path, body, idempotencyKey);
            } catch (BackendException e) {
                if (e.status() < 500) {
                    throw e;
                }
                last = e;
            } catch (IOException e) {
                last = new IllegalStateException("Cannot reach the backend: " + e.getMessage(), e);
            }
            if (attempt < ATTEMPTS - 1) {
                pause(backoffMillis[Math.min(attempt, backoffMillis.length - 1)]);
            }
        }
        throw last;
    }

    private Optional<JsonNode> once(String method, String path, Object body, String idempotencyKey)
            throws IOException {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(base + path)).timeout(timeout)
                .header("Authorization", "Runner " + apiKey).header("Accept", "application/json");
        if (idempotencyKey != null) {
            b.header("Idempotency-Key", idempotencyKey);
        }
        if (body != null) {
            b.header("Content-Type", "application/json")
                    .method(method, HttpRequest.BodyPublishers.ofString(
                            body instanceof JsonNode n ? n.toString() : mapper.writeValueAsString(body),
                            StandardCharsets.UTF_8));
        } else {
            b.method(method, HttpRequest.BodyPublishers.noBody());
        }
        try {
            HttpResponse<String> r = http.send(b.build(), HttpResponse.BodyHandlers.ofString());
            if (r.statusCode() == 204 || r.body() == null || r.body().isBlank() && r.statusCode() < 300) {
                return Optional.empty();
            }
            if (r.statusCode() >= 300) {
                throw new BackendException(r.statusCode(), r.body());
            }
            return Optional.of(mapper.readTree(r.body()));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted", e);
        }
    }

    private static void pause(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
