package com.eo.sentinel.job;

import com.eo.sentinel.common.Json;
import com.eo.sentinel.finding.FindingService;
import com.eo.sentinel.incident.IncidentModels.OccurrencesResponse;
import com.eo.sentinel.incident.IncidentService;
import com.eo.sentinel.incident.OccurrencesRequest;
import com.eo.sentinel.job.JobModels.JobAssignment;
import com.eo.sentinel.job.JobModels.JobView;
import com.eo.sentinel.job.JobModels.LockedJob;
import com.eo.sentinel.runner.RunnerPrincipal;
import com.eo.sentinel.runner.RunnerStore;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;

/**
 * Everything a runner does to a job, one transaction per call. The three write steps (occurrences,
 * complete, fail) are idempotent on the Idempotency-Key header, so a retry after a network failure
 * returns the first answer instead of repeating the work.
 */
@Service
public class RunnerJobService {

    public record HelloResponse(UUID runnerId, boolean workAvailable) {
    }

    private final JobService jobs;
    private final IncidentService incidents;
    private final FindingService findings;
    private final IdempotencyStore idem;
    private final RunnerStore runners;
    private final WorkSignal signal;
    private final Json json;

    public RunnerJobService(JobService jobs, IncidentService incidents, FindingService findings,
            IdempotencyStore idem, RunnerStore runners, WorkSignal signal, Json json) {
        this.jobs = jobs;
        this.incidents = incidents;
        this.findings = findings;
        this.idem = idem;
        this.runners = runners;
        this.signal = signal;
        this.json = json;
    }

    public HelloResponse hello(RunnerPrincipal runner, String version, String hostname) {
        runners.hello(runner.id(), version, hostname);
        return new HelloResponse(runner.id(), signal.hasPending());
    }

    /** Idle polls are answered from memory; the database is only touched when there is work. */
    public Optional<JobAssignment> next(RunnerPrincipal runner) {
        runners.touchLastSeen(runner.id());
        if (!signal.hasPending()) {
            return Optional.empty();
        }
        return jobs.claim(runner);
    }

    public JobService.DailyJob daily(RunnerPrincipal runner, String environment) {
        return jobs.createDaily(environment, runner);
    }

    public List<JobAssignment> listByStatus(String status) {
        return jobs.listByStatus(status);
    }

    public JobView get(UUID id) {
        return jobs.get(id);
    }

    public JobView heartbeat(UUID id, RunnerPrincipal runner, String stage, String message) {
        return jobs.heartbeat(id, runner, stage, message);
    }

    public JobView startAnalysis(UUID id, RunnerPrincipal runner) {
        return jobs.startAnalysis(id, runner);
    }

    @Transactional
    public JsonNode occurrences(UUID id, RunnerPrincipal runner, String key, OccurrencesRequest req) {
        Optional<JsonNode> cached = idem.find(id, key, "occurrences");
        if (cached.isPresent()) {
            return cached.get();
        }
        LockedJob job = jobs.lockOwned(id, runner, "CLAIMED", "COLLECTING");
        OccurrencesResponse resp = incidents.ingest(job, req);
        jobs.finish(id, resp.jobStatus());
        jobs.event(id, resp.jobStatus(), "Collected " + req.linesRead() + " lines into " + req.groups().size()
                + " groups; " + resp.activeIncidents() + " need review");
        idem.save(id, key, "occurrences", resp);
        return json.tree(resp);
    }

    @Transactional
    public JsonNode complete(UUID id, RunnerPrincipal runner, String key, JsonNode result) {
        Optional<JsonNode> cached = idem.find(id, key, "complete");
        if (cached.isPresent()) {
            return cached.get();
        }
        LockedJob job = jobs.lockOwned(id, runner, "ANALYSING");
        int stored = findings.store(job, result);
        jobs.finish(id, "COMPLETED");
        jobs.event(id, "COMPLETED", "Analysis stored: " + stored + " findings");
        Map<String, Object> response = Map.of("status", "COMPLETED", "findings", stored);
        idem.save(id, key, "complete", response);
        return json.tree(response);
    }

    @Transactional
    public JsonNode fail(UUID id, RunnerPrincipal runner, String key, String code, String message) {
        Optional<JsonNode> cached = idem.find(id, key, "fail");
        if (cached.isPresent()) {
            return cached.get();
        }
        JobView view = jobs.fail(id, runner, code, message);
        idem.save(id, key, "fail", view);
        return json.tree(view);
    }
}
