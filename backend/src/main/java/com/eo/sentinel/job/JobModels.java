package com.eo.sentinel.job;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import tools.jackson.databind.JsonNode;

/** Read models for investigation jobs. */
public final class JobModels {

    private JobModels() {
    }

    public record JobView(UUID id, String environment, String type, Instant windowStart, Instant windowEnd,
            String status, int attempt, int maxAttempts, UUID runnerId, String runnerName, JsonNode deployedShas,
            String deployedShaSource, Integer linesRead, Integer groupsFound, Integer stitchingFailures,
            JsonNode redactionCounts, String errorCode, String errorMessage, Instant createdAt, Instant startedAt,
            Instant completedAt) {
    }

    public record JobEvent(long id, String stage, String message, Instant at) {
    }

    public record JobDetail(JobView job, List<JobEvent> events) {
    }

    /** What a runner needs to start work on a job. */
    public record JobAssignment(UUID id, String environment, String lokiSelector, String type, Instant windowStart,
            Instant windowEnd, String status, int attempt) {
    }

    /** A job row locked for update, used for state-machine checks. */
    public record LockedJob(UUID id, UUID environmentId, String environment, String status, UUID runnerId,
            int attempt, int maxAttempts) {
    }
}
