package com.eo.sentinel.job;

import com.eo.sentinel.auth.AuthController;
import com.eo.sentinel.job.JobModels.JobDetail;
import com.eo.sentinel.job.JobModels.JobView;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/jobs")
@PreAuthorize("hasAnyRole('ADMIN','VIEWER')")
public class JobController {

    public record CreateJobRequest(@NotBlank String environment, @NotNull Instant windowStart,
            @NotNull Instant windowEnd) {
    }

    private final JobService jobs;

    public JobController(JobService jobs) {
        this.jobs = jobs;
    }

    @GetMapping
    public List<JobView> list(@RequestParam(required = false) String environment,
            @RequestParam(defaultValue = "25") int limit) {
        return jobs.list(environment, limit);
    }

    @GetMapping("/{id}")
    public JobDetail detail(@PathVariable UUID id) {
        return jobs.detail(id);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasRole('ADMIN')")
    public JobView create(Authentication auth, @Valid @RequestBody CreateJobRequest req) {
        return jobs.createManual(req.environment(), req.windowStart(), req.windowEnd(),
                AuthController.userId(auth), auth.getName());
    }

    @PostMapping("/{id}/cancel")
    @PreAuthorize("hasRole('ADMIN')")
    public JobView cancel(Authentication auth, @PathVariable UUID id) {
        return jobs.cancel(id, auth.getName());
    }
}
