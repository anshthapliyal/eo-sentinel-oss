package com.eo.sentinel.incident;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;
import java.util.Map;

/** Sanitised, grouped evidence a runner submits for one job. */
public record OccurrencesRequest(
        @PositiveOrZero int linesRead,
        @PositiveOrZero int stitchingFailures,
        @Size(max = 50) Map<String, Integer> redactionCounts,
        @Size(max = 10) Map<String, String> deployedShas,
        @Size(max = 40) String deployedShaSource,
        @NotNull @Size(max = 500) List<@Valid Group> groups) {

    public record Group(
            @NotBlank @Size(max = 10) String level,
            @Size(max = 300) String exceptionType,
            @Size(max = 300) String logger,
            @NotBlank @Size(max = 1000) String normalisedMessage,
            @Size(max = 2000) String message,
            @Size(max = 400) String appFrame,
            @Size(max = 300) String endpoint,
            @NotNull Instant firstSeen,
            @NotNull Instant lastSeen,
            @Positive int count,
            @Size(max = 5) List<@Valid Occurrence> occurrences) {
    }

    public record Occurrence(
            @NotNull Instant at,
            @Size(max = 100) String traceId,
            @NotBlank @Size(max = 8192) String excerpt,
            @Size(max = 30) List<@Size(max = 300) String> stack,
            @Size(max = 30) List<@Size(max = 300) String> callPath,
            @Size(max = 20) String evidenceId) {
    }
}
