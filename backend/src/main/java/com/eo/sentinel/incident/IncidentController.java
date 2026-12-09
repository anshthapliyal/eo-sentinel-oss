package com.eo.sentinel.incident;

import com.eo.sentinel.incident.IncidentModels.IncidentDetail;
import com.eo.sentinel.incident.IncidentModels.IncidentSummary;
import com.eo.sentinel.incident.IncidentModels.Page;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.UUID;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/incidents")
@PreAuthorize("hasAnyRole('ADMIN','VIEWER')")
public class IncidentController {

    public record StatusRequest(@NotBlank String status, @Size(max = 1000) String reason) {
    }

    private final IncidentService incidents;

    public IncidentController(IncidentService incidents) {
        this.incidents = incidents;
    }

    @GetMapping
    public Page<IncidentSummary> list(@RequestParam(required = false) String environment,
            @RequestParam(required = false) String status, @RequestParam(required = false) String severity,
            @RequestParam(required = false) UUID jobId, @RequestParam(required = false) String q,
            @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "25") int size) {
        return incidents.list(environment, status, severity, jobId, q, page, size);
    }

    @GetMapping("/{id}")
    public IncidentDetail detail(@PathVariable UUID id) {
        return incidents.detail(id);
    }

    @PatchMapping("/{id}/status")
    @PreAuthorize("hasRole('ADMIN')")
    public IncidentSummary changeStatus(Authentication auth, @PathVariable UUID id,
            @Valid @RequestBody StatusRequest req) {
        return incidents.changeStatus(id, req.status(), req.reason(), auth.getName());
    }
}
