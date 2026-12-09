package com.eo.sentinel.runner;

import com.eo.sentinel.common.ApiException;
import com.eo.sentinel.common.AuditLog;
import com.eo.sentinel.runner.RunnerStore.CreatedRunner;
import com.eo.sentinel.runner.RunnerStore.RunnerView;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.UUID;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** Administrators create and revoke runner keys. The key is returned once and never stored. */
@RestController
@RequestMapping("/api/runners")
@PreAuthorize("hasRole('ADMIN')")
public class RunnerAdminController {

    public record CreateRunnerRequest(@NotBlank @Size(max = 100)
            @Pattern(regexp = "[A-Za-z0-9._-]+", message = "letters, digits, dot, dash and underscore only")
            String name) {
    }

    private final RunnerStore runners;
    private final AuditLog audit;

    public RunnerAdminController(RunnerStore runners, AuditLog audit) {
        this.runners = runners;
        this.audit = audit;
    }

    @GetMapping
    public List<RunnerView> list() {
        return runners.list();
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public CreatedRunner create(Authentication auth, @Valid @RequestBody CreateRunnerRequest req) {
        try {
            CreatedRunner created = runners.create(req.name());
            audit.record(auth.getName(), "RUNNER_CREATED", created.runner().id().toString(), req.name());
            return created;
        } catch (DuplicateKeyException e) {
            throw ApiException.conflict("RUNNER_NAME_TAKEN", "A runner with this name already exists");
        }
    }

    @PostMapping("/{id}/revoke")
    public RunnerView revoke(Authentication auth, @PathVariable UUID id) {
        if (!runners.revoke(id) && runners.get(id).isEmpty()) {
            throw ApiException.notFound("Runner");
        }
        audit.record(auth.getName(), "RUNNER_REVOKED", id.toString(), null);
        return runners.get(id).orElseThrow();
    }
}
