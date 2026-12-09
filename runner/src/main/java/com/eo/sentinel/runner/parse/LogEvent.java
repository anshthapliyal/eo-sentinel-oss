package com.eo.sentinel.runner.parse;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/** One logical log record: a header line plus any continuation lines (a stack trace, for instance). */
public final class LogEvent {

    private final Instant at;
    private final String stream;
    private final String thread;
    private final String level;
    private final String logger;
    private final String traceId;
    private final String message;
    private final List<String> continuation = new ArrayList<>();

    public LogEvent(Instant at, String stream, String thread, String level, String logger, String traceId,
            String message) {
        this.at = at;
        this.stream = stream;
        this.thread = thread;
        this.level = level;
        this.logger = logger;
        this.traceId = traceId;
        this.message = message;
    }

    public Instant at() { return at; }
    public String stream() { return stream; }
    public String thread() { return thread; }
    public String level() { return level; }
    public String logger() { return logger; }
    /** Empty when the line carried no trace id. */
    public String traceId() { return traceId; }
    public String message() { return message; }
    public List<String> continuation() { return continuation; }

    /** The record as it was logged, minus user and session identifiers (those are dropped at parse time). */
    public String render() {
        StringBuilder sb = new StringBuilder();
        sb.append(at).append(' ').append(level).append(' ').append(logger).append(" - ").append(message);
        for (String c : continuation) {
            sb.append('\n').append(c);
        }
        return sb.toString();
    }
}
