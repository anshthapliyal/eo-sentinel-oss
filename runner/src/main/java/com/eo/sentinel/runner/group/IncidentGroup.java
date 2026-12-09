package com.eo.sentinel.runner.group;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/** Events that are the same defect: same level, root exception (or logger), normalised message and frame. */
public final class IncidentGroup {

    /** One representative, already redacted, occurrence. {@code evidenceId} is like L1, L2... */
    public record Occurrence(Instant at, String traceId, String excerpt, List<String> stack, List<String> callPath,
            String evidenceId) {
    }

    private final String level;
    private final String exceptionType;
    private final String logger;
    private final String normalisedMessage;
    private final String appFrame;
    private String message;
    private String endpoint;
    private Instant firstSeen;
    private Instant lastSeen;
    private int count;
    private final List<Occurrence> occurrences = new ArrayList<>();
    /** Set after the backend has accepted the group (its incident fingerprint). */
    private String fingerprint;

    public IncidentGroup(String level, String exceptionType, String logger, String normalisedMessage,
            String appFrame) {
        this.level = level;
        this.exceptionType = exceptionType;
        this.logger = logger;
        this.normalisedMessage = normalisedMessage;
        this.appFrame = appFrame;
    }

    public String key() {
        return String.join("|", level, exceptionType == null ? "" : exceptionType,
                exceptionType == null ? logger : "", normalisedMessage, appFrame == null ? "" : appFrame);
    }

    void add(Instant at, String message, String endpoint) {
        count++;
        if (firstSeen == null || at.isBefore(firstSeen)) {
            firstSeen = at;
        }
        if (lastSeen == null || at.isAfter(lastSeen)) {
            lastSeen = at;
        }
        if (this.message == null) {
            this.message = message;
        }
        if (this.endpoint == null) {
            this.endpoint = endpoint;
        }
    }

    public String level() { return level; }
    public String exceptionType() { return exceptionType; }
    public String logger() { return logger; }
    public String normalisedMessage() { return normalisedMessage; }
    public String appFrame() { return appFrame; }
    public String message() { return message; }
    public String endpoint() { return endpoint; }
    public Instant firstSeen() { return firstSeen; }
    public Instant lastSeen() { return lastSeen; }
    public int count() { return count; }
    public List<Occurrence> occurrences() { return occurrences; }
    public String fingerprint() { return fingerprint; }
    public void fingerprint(String fingerprint) { this.fingerprint = fingerprint; }
}
