package com.eo.sentinel.runner.job;

import com.eo.sentinel.runner.client.BackendClient;
import com.eo.sentinel.runner.client.BackendClient.Assignment;
import com.eo.sentinel.runner.client.BackendClient.BackendException;
import com.eo.sentinel.runner.client.LokiClient;
import com.eo.sentinel.runner.client.LokiClient.LokiException;
import com.eo.sentinel.runner.client.LokiClient.ReadResult;
import com.eo.sentinel.runner.config.RunnerProperties;
import com.eo.sentinel.runner.group.EventGrouper;
import com.eo.sentinel.runner.group.IncidentGroup;
import com.eo.sentinel.runner.parse.LogParser;
import com.eo.sentinel.runner.parse.LogParser.ParseResult;
import com.eo.sentinel.runner.parse.StackAnalyzer;
import com.eo.sentinel.runner.sanitise.Redactor;
import com.eo.sentinel.runner.source.SourceCollector;
import com.eo.sentinel.runner.source.SourceCollector.SourceFile;
import com.eo.sentinel.runner.source.SourceResolver;
import com.eo.sentinel.runner.source.SourceResolver.Resolved;
import com.eo.sentinel.runner.workspace.WorkspaceBuilder;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * The collect pipeline for one claimed job: read Loki, stitch and parse, redact, group, resolve the
 * deployed commit, gather source, submit the sanitised groups, then lay out the workspace for Claude.
 * Any failure is reported to the backend so the job is retried or surfaced, never left to expire silently.
 */
public class JobProcessor {

    /** What happened to a job, for the console and the daemon log. */
    public record Outcome(UUID jobId, boolean success, String jobStatus, int groups, int linesRead, String message) {
    }

    private static final Logger log = LoggerFactory.getLogger(JobProcessor.class);
    /** The backend accepts at most this many groups per job. */
    private static final int MAX_GROUPS = 500;

    private final BackendClient backend;
    private final LokiClient loki;
    private final SourceResolver sources;
    private final WorkspaceBuilder workspaces;
    private final RunnerProperties props;
    private final JsonMapper mapper;

    public JobProcessor(BackendClient backend, LokiClient loki, SourceResolver sources, WorkspaceBuilder workspaces,
            RunnerProperties props, JsonMapper mapper) {
        this.backend = backend;
        this.loki = loki;
        this.sources = sources;
        this.workspaces = workspaces;
        this.props = props;
        this.mapper = mapper;
    }

    public Outcome process(Assignment job) {
        log.info("Processing job {} ({} to {}, attempt {})", job.id(), job.windowStart(), job.windowEnd(),
                job.attempt());
        try (HeartbeatKeeper keeper = new HeartbeatKeeper(backend, job.id(), props.daemon().heartbeatSeconds())) {
            return collect(job);
        } catch (LokiException e) {
            return fail(job, "GRAFANA_UNAVAILABLE", e.getMessage());
        } catch (BackendException e) {
            return fail(job, e.status() == 422 || e.status() == 400 ? "INVALID_PAYLOAD" : "BACKEND_REJECTED",
                    e.getMessage());
        } catch (RuntimeException | java.io.IOException e) {
            log.error("Job {} failed", job.id(), e);
            return fail(job, "COLLECTION_FAILED", e.getClass().getSimpleName() + ": " + e.getMessage());
        }
    }

    private Outcome collect(Assignment job) throws java.io.IOException {
        Instant start = Instant.parse(job.windowStart());
        Instant end = Instant.parse(job.windowEnd());
        backend.heartbeat(job.id(), "COLLECTING", "Reading logs from Loki: " + job.lokiSelector());
        ReadResult read = loki.read(job.lokiSelector(), start, end);
        if (read.truncated()) {
            backend.heartbeat(job.id(), "TRUNCATED", "Stopped reading at " + read.truncatedReason()
                    + "; the window is only partly covered");
        }

        ParseResult parsed = new LogParser().parse(read.lines());
        Redactor redactor = new Redactor();
        StackAnalyzer analyzer = new StackAnalyzer(props.source().appPackage());
        List<IncidentGroup> groups = new EventGrouper(analyzer, redactor).group(parsed.events());
        if (groups.size() > MAX_GROUPS) {
            backend.heartbeat(job.id(), "GROUPS_CAPPED", "Found " + groups.size() + " incident groups; only the "
                    + MAX_GROUPS + " most significant are submitted");
            groups = new java.util.ArrayList<>(groups.subList(0, MAX_GROUPS));
        }
        backend.heartbeat(job.id(), "PARSED", "Parsed " + parsed.linesRead() + " lines into " + parsed.events().size()
                + " records and " + groups.size() + " incident groups (" + parsed.stitchingFailures()
                + " lines could not be stitched)");
        if (redactor.sensitiveDetected()) {
            backend.heartbeat(job.id(), "SENSITIVE_DATA_DETECTED",
                    "Secret-like values (password, token, key) were found in the logs and masked");
        }

        Resolved resolved = sources.resolve();
        JsonNode response = backend.submitOccurrences(job.id(),
                request(parsed, redactor, resolved, groups), "occ-" + job.id() + "-" + job.attempt());
        ArrayNode refs = (ArrayNode) response.path("incidents");
        Set<String> suppressed = new HashSet<>();
        for (int i = 0; i < groups.size() && i < refs.size(); i++) {
            JsonNode ref = refs.get(i);
            groups.get(i).fingerprint(ref.path("fingerprint").asString());
            String status = ref.path("status").asString();
            if (status.equals("SUPPRESSED") || status.equals("IGNORED")) {
                suppressed.add(ref.path("fingerprint").asString());
            }
        }

        String jobStatus = response.path("jobStatus").asString();
        if (!groups.isEmpty() && "READY_FOR_REVIEW".equals(jobStatus)) {
            // Source is gathered only for the incidents that will be analysed: the backend has now said which
            // groups are suppressed by noise rules, so their classes are not worth showing Claude.
            List<IncidentGroup> toAnalyse = groups.stream()
                    .filter(g -> g.fingerprint() != null && !suppressed.contains(g.fingerprint()))
                    .limit(props.claude().maxIncidents()).toList();
            List<SourceFile> files = new SourceCollector(props.source().appPackage(), props.source().maxFiles(),
                    props.source().maxTotalBytes(), props.source().maxFileBytes(), new Redactor())
                    .collect(toAnalyse, resolved);
            // Logged, not sent: once the evidence is submitted the job is READY_FOR_REVIEW and the backend no
            // longer accepts progress heartbeats for it (it would answer 409 and fail the whole job).
            log.info("Job {}: using {} source files from {} ({})", job.id(), files.size(), resolved.shas(),
                    resolved.source());
            String schema = backend.resultSchema("1");
            workspaces.build(new WorkspaceBuilder.Input(job.id(), job.environment(), start, end, resolved.shas(),
                    resolved.source(), parsed.linesRead(), parsed.stitchingFailures(), redactor.counts(), groups,
                    suppressed, files, schema, props.claude().maxIncidents()));
        }
        String message = jobStatus.equals("COMPLETED") ? "No incidents need review"
                : response.path("activeIncidents").asInt() + " incidents ready for analysis";
        return new Outcome(job.id(), true, jobStatus, groups.size(), parsed.linesRead(), message);
    }

    private JsonNode request(ParseResult parsed, Redactor redactor, Resolved resolved, List<IncidentGroup> groups) {
        ObjectNode body = mapper.createObjectNode();
        body.put("linesRead", parsed.linesRead()).put("stitchingFailures", parsed.stitchingFailures());
        ObjectNode red = body.putObject("redactionCounts");
        redactor.counts().forEach(red::put);
        ObjectNode shas = body.putObject("deployedShas");
        resolved.shas().forEach(shas::put);
        body.put("deployedShaSource", resolved.source());
        ArrayNode arr = body.putArray("groups");
        for (IncidentGroup g : groups) {
            ObjectNode n = arr.addObject();
            n.put("level", g.level()).put("exceptionType", g.exceptionType()).put("logger", g.logger());
            n.put("normalisedMessage", g.normalisedMessage()).put("message", g.message());
            n.put("appFrame", g.appFrame()).put("endpoint", g.endpoint());
            n.put("firstSeen", g.firstSeen().toString()).put("lastSeen", g.lastSeen().toString());
            n.put("count", g.count());
            ArrayNode occ = n.putArray("occurrences");
            for (IncidentGroup.Occurrence o : g.occurrences()) {
                ObjectNode on = occ.addObject();
                on.put("at", o.at().toString()).put("traceId", o.traceId()).put("excerpt", o.excerpt());
                ArrayNode stack = on.putArray("stack");
                o.stack().forEach(s -> stack.add(s.length() > 300 ? s.substring(0, 300) : s));
                ArrayNode path = on.putArray("callPath");
                o.callPath().forEach(path::add);
                on.put("evidenceId", o.evidenceId());
            }
        }
        return body;
    }

    private Outcome fail(Assignment job, String code, String message) {
        log.warn("Job {} failed: {} - {}", job.id(), code, message);
        try {
            backend.fail(job.id(), code, message == null ? code : message, "fail-" + UUID.randomUUID());
        } catch (RuntimeException e) {
            log.error("Could not report the failure of job {} to the backend: {}", job.id(), e.getMessage());
        }
        return new Outcome(job.id(), false, "FAILED", 0, 0, code + ": " + message);
    }
}
