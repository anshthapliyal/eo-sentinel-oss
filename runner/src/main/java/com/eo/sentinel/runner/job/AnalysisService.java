package com.eo.sentinel.runner.job;

import com.eo.sentinel.runner.analysis.ClaudeInvoker;
import com.eo.sentinel.runner.analysis.ClaudeInvoker.ClaudeException;
import com.eo.sentinel.runner.analysis.ResultValidator;
import com.eo.sentinel.runner.client.BackendClient;
import com.eo.sentinel.runner.client.BackendClient.BackendException;
import com.eo.sentinel.runner.workspace.Workspace;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Turns a collected job into findings, by either route: {@link #analyze} runs Claude
 * Code headless with read-only tools; {@link #submit} takes a result written in an interactive session.
 * Either way the result is validated here first and again by the backend, which has the final say.
 * A job that fails analysis returns to READY_FOR_REVIEW with the reasons, so it can be retried.
 */
public class AnalysisService implements Analyser {

    private static final Logger log = LoggerFactory.getLogger(AnalysisService.class);
    private static final int ATTEMPTS = 2;

    public record Outcome(UUID jobId, boolean success, String message) {
    }

    private final BackendClient backend;
    private final ClaudeInvoker claude;
    private final ResultValidator validator;
    private final Path workspacesRoot;
    private final JsonMapper mapper;
    private final Duration timeout;
    private final int heartbeatSeconds;

    public AnalysisService(BackendClient backend, ClaudeInvoker claude, ResultValidator validator,
            Path workspacesRoot, JsonMapper mapper, Duration timeout, int heartbeatSeconds) {
        this.backend = backend;
        this.claude = claude;
        this.validator = validator;
        this.workspacesRoot = workspacesRoot;
        this.mapper = mapper;
        this.timeout = timeout;
        this.heartbeatSeconds = heartbeatSeconds;
    }

    @Override
    public boolean hasWorkspace(UUID jobId) {
        return Files.isRegularFile(workspacesRoot.resolve(jobId.toString()).resolve("incidents.json"));
    }

    public Workspace workspace(UUID jobId) {
        Path dir = workspacesRoot.resolve(jobId.toString());
        if (!Files.isRegularFile(dir.resolve("incidents.json"))) {
            throw new IllegalStateException("No workspace for job " + jobId + " under " + workspacesRoot
                    + ". It is only on the machine that collected it, and is removed after 14 days.");
        }
        return new Workspace(dir, jobId);
    }

    /** Non-interactive route: run Claude Code on the job's workspace and submit what it finds. */
    @Override
    public Outcome analyze(UUID jobId) {
        Workspace ws;
        String schema;
        try {
            ws = workspace(jobId);
            schema = Files.readString(ws.file("schema.json"), StandardCharsets.UTF_8);
            backend.startAnalysis(jobId);
        } catch (IllegalStateException | IOException | BackendException e) {
            return new Outcome(jobId, false, e.getMessage());
        }
        try (HeartbeatKeeper keeper = new HeartbeatKeeper(backend, jobId, heartbeatSeconds)) {
            String prompt = Files.readString(ws.file("prompt.md"), StandardCharsets.UTF_8);
            List<String> lastErrors = List.of();
            for (int attempt = 1; attempt <= ATTEMPTS; attempt++) {
                backend.heartbeat(jobId, "ANALYSING", "Running Claude Code (attempt " + attempt + ")");
                String effective = attempt == 1 ? prompt : prompt + "\n\nYour previous answer failed validation:\n- "
                        + String.join("\n- ", lastErrors) + "\nFix these problems.";
                JsonNode result = claude.run(ws, effective, schema, timeout).structured();
                lastErrors = validator.validate(result, schema, ws);
                if (lastErrors.isEmpty()) {
                    write(ws, result);
                    return complete(ws, result);
                }
                log.warn("Claude's result for job {} failed validation (attempt {}): {}", jobId, attempt, lastErrors);
            }
            return release(jobId, "RESULT_INVALID", "The result failed validation: " + String.join("; ", lastErrors));
        } catch (ClaudeException e) {
            return release(jobId, "CLAUDE_FAILED", e.getMessage());
        } catch (IOException | RuntimeException e) {
            return release(jobId, "ANALYSIS_FAILED", e.getClass().getSimpleName() + ": " + e.getMessage());
        }
    }

    /** Interactive route: validate and submit the result file written in the workspace. */
    public Outcome submit(UUID jobId) {
        try {
            Workspace ws = workspace(jobId);
            if (!Files.isRegularFile(ws.resultFile())) {
                return new Outcome(jobId, false, "No " + Workspace.RESULT_FILE + " in " + ws.dir()
                        + ". Run Claude Code in that folder first.");
            }
            JsonNode result = mapper.readTree(Files.readString(ws.resultFile(), StandardCharsets.UTF_8));
            String schema = Files.readString(ws.file("schema.json"), StandardCharsets.UTF_8);
            List<String> errors = validator.validate(result, schema, ws);
            if (!errors.isEmpty()) {
                return new Outcome(jobId, false, "The result failed validation:\n - " + String.join("\n - ", errors));
            }
            backend.startAnalysis(jobId);
            return complete(ws, result);
        } catch (IllegalStateException | IOException | BackendException e) {
            return new Outcome(jobId, false, e.getMessage());
        }
    }

    private Outcome complete(Workspace ws, JsonNode result) {
        try {
            JsonNode response = backend.complete(ws.jobId(), result, "complete-" + UUID.randomUUID());
            return new Outcome(ws.jobId(), true, "Stored " + response.path("findings").asInt() + " findings");
        } catch (BackendException e) {
            return release(ws.jobId(), "COMPLETE_REJECTED", e.getMessage());
        }
    }

    /** Hands the job back to READY_FOR_REVIEW with the reason visible in the dashboard. */
    private Outcome release(UUID jobId, String code, String message) {
        log.warn("Analysis of job {} did not finish: {} - {}", jobId, code, message);
        try {
            backend.fail(jobId, code, message == null ? code : message, "fail-" + UUID.randomUUID());
        } catch (RuntimeException e) {
            log.error("Could not report the failure of job {}: {}", jobId, e.getMessage());
        }
        return new Outcome(jobId, false, code + ": " + message);
    }

    private void write(Workspace ws, JsonNode result) throws IOException {
        Files.writeString(ws.resultFile(), mapper.writerWithDefaultPrettyPrinter().writeValueAsString(result),
                StandardCharsets.UTF_8);
    }
}
