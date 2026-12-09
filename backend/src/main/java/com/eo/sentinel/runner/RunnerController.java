package com.eo.sentinel.runner;

import com.eo.sentinel.incident.OccurrencesRequest;
import com.eo.sentinel.job.IdempotencyStore;
import com.eo.sentinel.job.JobModels.JobAssignment;
import com.eo.sentinel.job.JobModels.JobView;
import com.eo.sentinel.job.JobService;
import com.eo.sentinel.job.RunnerJobService;
import com.eo.sentinel.job.RunnerJobService.HelloResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;

/** The runner's API. Authenticated by runner key, never by a dashboard JWT. */
@RestController
@RequestMapping("/api/runner")
public class RunnerController {

    public record HelloRequest(@Size(max = 40) String version, @Size(max = 120) String hostname) {
    }

    public record HeartbeatRequest(@Size(max = 40) String stage, @Size(max = 1000) String message) {
    }

    public record DailyRequest(@Size(max = 20) String environment) {
    }

    public record FailRequest(@NotBlank @Size(max = 60) String code, @NotBlank @Size(max = 1000) String message) {
    }

    private final RunnerJobService service;

    public RunnerController(RunnerJobService service) {
        this.service = service;
    }

    @PostMapping("/hello")
    public HelloResponse hello(@AuthenticationPrincipal RunnerPrincipal runner,
            @Valid @RequestBody HelloRequest req) {
        return service.hello(runner, req.version(), req.hostname());
    }

    /** 204 when there is nothing to do; answered without touching the database. */
    @GetMapping("/jobs/next")
    public ResponseEntity<JobAssignment> next(@AuthenticationPrincipal RunnerPrincipal runner) {
        return service.next(runner).map(ResponseEntity::ok).orElseGet(() -> ResponseEntity.noContent().build());
    }

    /**
     * Today's daily investigation (201 when this call created it, 200 when it already existed). Started by
     * the runner's {@code daily} command from the laptop's scheduler, because the hosted service sleeps
     * when idle and cannot be trusted to keep a schedule.
     */
    @PostMapping("/jobs/daily")
    public ResponseEntity<JobService.DailyJob> daily(@AuthenticationPrincipal RunnerPrincipal runner,
            @Valid @RequestBody(required = false) DailyRequest req) {
        String env = req == null || req.environment() == null || req.environment().isBlank() ? "UAT"
                : req.environment();
        JobService.DailyJob daily = service.daily(runner, env);
        return ResponseEntity.status(daily.created() ? 201 : 200).body(daily);
    }

    @GetMapping("/jobs")
    public List<JobAssignment> list(@RequestParam(defaultValue = "READY_FOR_REVIEW") String status) {
        return service.listByStatus(status);
    }

    @GetMapping("/jobs/{id}")
    public JobView get(@PathVariable UUID id) {
        return service.get(id);
    }

    @PostMapping("/jobs/{id}/heartbeat")
    public JobView heartbeat(@PathVariable UUID id, @AuthenticationPrincipal RunnerPrincipal runner,
            @Valid @RequestBody HeartbeatRequest req) {
        return service.heartbeat(id, runner, req.stage(), req.message());
    }

    @PostMapping("/jobs/{id}/occurrences")
    public JsonNode occurrences(@PathVariable UUID id, @AuthenticationPrincipal RunnerPrincipal runner,
            @RequestHeader(value = "Idempotency-Key", required = false) String key,
            @Valid @RequestBody OccurrencesRequest req) {
        return service.occurrences(id, runner, IdempotencyStore.requireKey(key), req);
    }

    @PostMapping("/jobs/{id}/analysis/start")
    public JobView startAnalysis(@PathVariable UUID id, @AuthenticationPrincipal RunnerPrincipal runner) {
        return service.startAnalysis(id, runner);
    }

    @PostMapping("/jobs/{id}/complete")
    public JsonNode complete(@PathVariable UUID id, @AuthenticationPrincipal RunnerPrincipal runner,
            @RequestHeader(value = "Idempotency-Key", required = false) String key, @RequestBody JsonNode result) {
        return service.complete(id, runner, IdempotencyStore.requireKey(key), result);
    }

    @PostMapping("/jobs/{id}/fail")
    public JsonNode fail(@PathVariable UUID id, @AuthenticationPrincipal RunnerPrincipal runner,
            @RequestHeader(value = "Idempotency-Key", required = false) String key,
            @Valid @RequestBody FailRequest req) {
        return service.fail(id, runner, IdempotencyStore.requireKey(key), req.code(), req.message());
    }

    /** The JSON Schema the analysis result must satisfy, so the runner and backend never drift apart. */
    @GetMapping(value = "/schema/investigation-result/{version}", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<String> schema(@PathVariable String version) throws IOException {
        if (!"1".equals(version)) {
            return ResponseEntity.notFound().build();
        }
        try (InputStream in = new ClassPathResource("schemas/investigation-result-v1.json").getInputStream()) {
            return ResponseEntity.ok(new String(in.readAllBytes(), StandardCharsets.UTF_8));
        }
    }
}
