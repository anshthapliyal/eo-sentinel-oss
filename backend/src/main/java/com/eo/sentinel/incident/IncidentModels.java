package com.eo.sentinel.incident;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import tools.jackson.databind.JsonNode;

public final class IncidentModels {

    private IncidentModels() {
    }

    public record IncidentSummary(UUID id, String environment, String fingerprint, String title, String level,
            String severity, String status, String category, String exceptionType, String logger, String appFrame,
            String endpoint, Instant firstSeen, Instant lastSeen, long occurrenceCount, Integer jobOccurrenceCount) {
    }

    public record OccurrenceView(UUID id, UUID jobId, Instant occurredAt, String traceId, String excerpt,
            JsonNode stack, JsonNode callPath, String evidenceId) {
    }

    public record HistoryEntry(long id, String fromStatus, String toStatus, String reason, String actor, Instant at) {
    }

    public record FixView(String description, String priority, String rationale) {
    }

    public record FindingView(UUID id, UUID jobId, String summary, String suggestedSeverity, String category,
            String confidence, JsonNode rootCause, JsonNode payload, Instant createdAt, List<FixView> fixes) {
    }

    public record JobStat(UUID jobId, int occurrenceCount, Instant firstSeen, Instant lastSeen) {
    }

    public record IncidentDetail(IncidentSummary incident, List<OccurrenceView> occurrences,
            List<HistoryEntry> history, List<FindingView> findings, List<JobStat> jobs) {
    }

    public record Page<T>(List<T> items, long total, int page, int size) {
    }

    public record IncidentRef(UUID incidentId, String fingerprint, String status, String severity,
            boolean isNew) {
    }

    public record OccurrencesResponse(String jobStatus, int activeIncidents, List<IncidentRef> incidents) {
    }
}
